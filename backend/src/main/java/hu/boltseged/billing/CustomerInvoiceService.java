package hu.boltseged.billing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hu.boltseged.account.*;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@Service
public class CustomerInvoiceService {
    private final ShipmentRepository shipments;
    private final ShipmentBillingSnapshotRepository snapshots;
    private final CustomerBillingBreakdownService breakdownService;
    private final CustomerBillingBreakdownRepository breakdowns;
    private final CustomerInvoiceRepository invoices;
    private final CustomerInvoiceShipmentRepository reservations;
    private final CustomerInvoiceDhlLineRepository lineReservations;
    private final IncrementalBillingService incrementalBilling;
    private final AccountRepository accounts;
    private final BillingoSettingsRepository settingsRepository;
    private final BillingoPartnerService partners;
    private final BillingoClient client;
    private final CustomerInvoiceCalculator calculator;
    private final BillingReconciliationService reconciliation;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public CustomerInvoiceService(ShipmentRepository shipments, ShipmentBillingSnapshotRepository snapshots,
                                  CustomerBillingBreakdownService breakdownService,
                                  CustomerBillingBreakdownRepository breakdowns, CustomerInvoiceRepository invoices,
                                  CustomerInvoiceShipmentRepository reservations, AccountRepository accounts,
                                  CustomerInvoiceDhlLineRepository lineReservations,
                                  IncrementalBillingService incrementalBilling,
                                  BillingoSettingsRepository settingsRepository, BillingoPartnerService partners,
                                  BillingoClient client, CustomerInvoiceCalculator calculator,
                                  BillingReconciliationService reconciliation, ObjectMapper json,
                                  TransactionTemplate transactions) {
        this.shipments = shipments; this.snapshots = snapshots; this.breakdownService = breakdownService;
        this.breakdowns = breakdowns; this.invoices = invoices; this.reservations = reservations;
        this.lineReservations = lineReservations; this.incrementalBilling = incrementalBilling;
        this.accounts = accounts; this.settingsRepository = settingsRepository; this.partners = partners;
        this.client = client; this.calculator = calculator; this.reconciliation = reconciliation;
        this.json = json; this.transactions = transactions;
    }

    @Transactional
    public List<Preview> preview(Collection<UUID> shipmentIds, LocalDate fulfillmentDate) {
        if (shipmentIds == null || shipmentIds.isEmpty()) throw bad("Jelölj ki legalább egy küldeményt.");
        List<Shipment> source = shipments.findAllById(new LinkedHashSet<>(shipmentIds));
        if (source.size() != new HashSet<>(shipmentIds).size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        BillingoSettings settings = settings();
        Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAll(source);
        Map<Key, List<Shipment>> groups = new LinkedHashMap<>();
        source.stream().sorted(Comparator.comparing(s -> s.getAccount().getId().toString())).forEach(shipment ->
                groups.computeIfAbsent(new Key(shipment.getAccount().getId(), shipment.getCurrency()), ignored -> new ArrayList<>()).add(shipment));
        return groups.values().stream().map(group -> previewGroup(group, settings, fulfillmentDate, selections)).toList();
    }

    @Transactional
    public Preview prepare(Collection<UUID> shipmentIds, LocalDate fulfillmentDate) {
        return prepareInternal(shipmentIds, fulfillmentDate, null, null);
    }

    @Transactional
    public UUID prepareExact(Collection<UUID> shipmentIds, LocalDate fulfillmentDate,
                             Set<UUID> expectedLineIds, UUID batchItemId) {
        Optional<CustomerInvoice> existing = invoices.findByBatchItemId(batchItemId);
        if (existing.isPresent()) return existing.get().getId();
        return prepareInternal(shipmentIds, fulfillmentDate, expectedLineIds, batchItemId).invoiceId();
    }

    private Preview prepareInternal(Collection<UUID> shipmentIds, LocalDate fulfillmentDate,
                                    Set<UUID> expectedLineIds, UUID batchItemId) {
        List<UUID> ids = shipmentIds == null ? List.of() : shipmentIds.stream().distinct().toList();
        if (ids.isEmpty()) throw bad("Jelölj ki legalább egy küldeményt.");
        List<Shipment> selected = shipments.findAllById(ids);
        if (selected.size() != ids.size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Set<UUID> accountIds = selected.stream().map(s -> s.getAccount().getId()).collect(java.util.stream.Collectors.toSet());
        Set<String> currencies = selected.stream().map(Shipment::getCurrency).collect(java.util.stream.Collectors.toSet());
        if (accountIds.size() != 1 || currencies.size() != 1) throw bad("Egy számlaművelet csak egy ügyfél és pénznem küldeményeit tartalmazhatja.");
        Account account = accounts.findByIdForBillingUpdate(accountIds.iterator().next()).orElseThrow();
        selected = shipments.findAllForBillingByIdIn(ids);
        if (selected.size() != ids.size()) throw new ResponseStatusException(HttpStatus.CONFLICT, "A küldemények időközben megváltoztak.");
        BillingoSettings settings = settings();
        Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAllForUpdate(selected);
        if (expectedLineIds != null) {
            Set<UUID> actualLineIds = new HashSet<>();
            selections.values().forEach(selection -> selection.lines().forEach(line -> actualLineIds.add(line.getId())));
            if (!actualLineIds.equals(expectedLineIds))
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A számlázható DHL költségek megváltoztak; frissítsd az előnézetet és erősítsd meg újra.");
        }
        Preview preview = previewGroup(selected, settings, fulfillmentDate, selections);
        if (!preview.errors().isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, String.join(" ", preview.errors()));
        UUID operationId = UUID.randomUUID();
        String vendorId = "BS-" + operationId.toString().replace("-", "");
        CustomerInvoice invoice = new CustomerInvoice(account, preview.currency(), vendorId, write(preview.partner()),
                write(preview.items()), write(FrozenSettings.from(settings)), preview.netTotal(), preview.vatTotal(), preview.grossTotal(),
                preview.agreedCustomerTotal(), preview.invoiceComment(), preview.fulfillmentDate(), preview.dueDate());
        if (batchItemId != null) invoice.attachBatchItem(batchItemId);
        for (Shipment shipment : selected) {
            IncrementalBillingService.Selection selection = selections.get(shipment.getId());
            CustomerInvoiceCalculator.Result allocation = calculator.calculateSources(List.of(source(selection)), settings);
            if (!allocation.errors().isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, String.join(" ", allocation.errors()));
            invoice.addShipment(new CustomerInvoiceShipment(invoice, shipment,
                    write(new CustomerAllocation(allocation.items(), allocation.netTotal(), allocation.vatTotal(), allocation.grossTotal(),
                            selection.lines().stream().map(DhlInvoiceShipmentLine::getId).toList(),
                            selection.shipmentMarkupApplied(), selection.ddMarkupApplied()))));
        }
        invoices.save(invoice);
        List<CustomerInvoiceDhlLine> exactReservations = selected.stream().flatMap(shipment ->
                selections.get(shipment.getId()).lines().stream().map(line -> new CustomerInvoiceDhlLine(invoice, line, shipment))).toList();
        lineReservations.saveAll(exactReservations);
        lineReservations.flush();
        return preview.withInvoiceId(invoice.getId(), vendorId);
    }

    public InvoiceView issue(UUID invoiceId, UUID adminId) {
        Dispatch dispatch = transactions.execute(status -> beginDispatch(invoiceId));
        if (dispatch == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        boolean documentCallStarted = false;
        try {
            BillingoPartnerService.PartnerResult partner = partners.synchronize(dispatch.accountId());
            ObjectNode body = documentRequest(dispatch, partner.partnerId());
            documentCallStarted = true;
            JsonNode response = client.createDocument(body);
            return completeIssued(invoiceId, adminId, partner.partnerId(), response);
        } catch (ResponseStatusException e) {
            markFailed(invoiceId, e.getReason() == null ? "A Billingo partner nem készíthető elő." : e.getReason(), documentCallStarted);
            throw e;
        } catch (BillingoClient.BillingoException e) {
            if (e.isUncertain()) {
                JsonNode found = null;
                try { found = client.findDocumentByVendorId(dispatch.vendorId()); } catch (RuntimeException ignored) {}
                if (found != null && found.path("id").asLong(0) > 0)
                    return completeIssued(invoiceId, adminId, dispatch.knownPartnerId(), found);
            }
            markFailed(invoiceId, e.getMessage(), e.isUncertain());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, e.getMessage());
        } catch (RuntimeException e) {
            markFailed(invoiceId,
                    documentCallStarted
                            ? "A Billingo dokumentum létrejöhetett, de a helyi mentés sikertelen; egyeztetés szükséges."
                            : "A Billingo-művelet előkészítése sikertelen.",
                    documentCallStarted);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    documentCallStarted
                            ? "A számla eredménye bizonytalan; Billingo-egyeztetés szükséges."
                            : "A Billingo-művelet nem sikerült.");
        }
    }

    public InvoiceView reconcile(UUID invoiceId, UUID adminId) {
        Dispatch dispatch = transactions.execute(status -> dispatchForReconciliation(invoiceId));
        JsonNode found = client.findDocumentByVendorId(dispatch.vendorId());
        if (found == null) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A Billingóban nem található a művelethez tartozó számla; ne indíts új kiállítást kézi ellenőrzés előtt.");
        return completeIssued(invoiceId, adminId, dispatch.knownPartnerId(), found);
    }

    public InvoiceView sendEmail(UUID invoiceId) {
        EmailDispatch dispatch = transactions.execute(status -> beginEmail(invoiceId));
        try {
            client.sendDocument(dispatch.documentId(), List.of(dispatch.email()));
            return transactions.execute(status -> { CustomerInvoice invoice = locked(invoiceId); invoice.emailSent(); return view(invoice); });
        } catch (RuntimeException e) {
            transactions.executeWithoutResult(status -> { CustomerInvoice invoice = locked(invoiceId); invoice.emailFailed(safe(e)); });
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, safe(e));
        }
    }

    public InvoiceView cancel(UUID invoiceId) {
        return transactions.execute(status -> {
            CustomerInvoice invoice = locked(invoiceId);
            if (!("PREPARED".equals(invoice.getStatus()) || "FAILED".equals(invoice.getStatus())))
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Csak biztosan ki nem állított, előkészített vagy sikertelen művelet szakítható meg.");
            List<CustomerInvoiceDhlLine> reserved = lineReservations.findByInvoiceId(invoiceId);
            if (reserved.stream().anyMatch(value -> !"RESERVED".equals(value.getStatus())))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A számlaművelet már felhasznált DHL költséget tartalmaz.");
            lineReservations.deleteAll(reserved);
            lineReservations.flush();
            invoice.cancelled();
            return view(invoice);
        });
    }

    @Transactional(readOnly = true)
    public Page<InvoiceView> listAdmin(Pageable pageable) { return invoices.findAllByOrderByCreatedAtDesc(pageable).map(this::view); }
    @Transactional(readOnly = true)
    public Page<InvoiceView> listCustomer(UUID accountId, Pageable pageable) { return invoices.findByAccountIdOrderByCreatedAtDesc(accountId, pageable).map(this::view); }
    @Transactional(readOnly = true)
    public CustomerInvoice detailed(UUID id) { return invoices.findDetailedById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)); }
    public byte[] downloadPdf(UUID id, UUID accountId, boolean admin) {
        CustomerInvoice invoice = detailed(id);
        if (!admin && !invoice.getAccount().getId().equals(accountId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (invoice.getBillingoDocumentId() == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Ehhez a tételhez nincs Billingo PDF.");
        return client.downloadDocument(invoice.getBillingoDocumentId());
    }

    private Preview previewGroup(List<Shipment> group, BillingoSettings settings, LocalDate fulfillmentDate,
                                 Map<UUID, IncrementalBillingService.Selection> selections) {
        Account account = group.getFirst().getAccount();
        List<String> errors = new ArrayList<>();
        if (!settings.isEnabled()) errors.add("A Billingo-integráció nincs engedélyezve.");
        if (settings.getDocumentBlockId() == null) errors.add("Nincs kiválasztva Billingo számlatömb.");
        if (settings.getBankAccountId() == null) errors.add("Nincs kiválasztva Billingo bankszámla.");
        if (account.isCustomerBillingExcluded()) errors.add("A fiók számlázásból kizárt.");
        BillingoPartnerService.PartnerSnapshot partner = null;
        try { partner = partners.validate(account); } catch (ResponseStatusException e) { errors.add(e.getReason()); }
        List<CustomerInvoiceCalculator.Source> groupSources = new ArrayList<>();
        List<ShipmentPreview> shipmentViews = new ArrayList<>();
        for (Shipment shipment : group) {
            if (!"CREATED".equals(shipment.getStatus())) { errors.add(reference(shipment) + ": a küldemény nem létrehozott állapotú."); continue; }
            IncrementalBillingService.Selection selection = selections.get(shipment.getId());
            errors.addAll(selection.errors().stream().map(message -> reference(shipment) + ": " + message).toList());
            if (!selection.billable()) {
                if (selection.errors().isEmpty()) errors.add(reference(shipment) + ": nincs új, számlázható DHL költség.");
                continue;
            }
            CustomerInvoiceCalculator.Source source = source(selection);
            groupSources.add(source);
            shipmentViews.add(new ShipmentPreview(shipment.getId(), shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                    selection.netTotal(), selection.currency(), selection.items(), selection.state()));
        }
        CustomerInvoiceCalculator.Result calculated = calculator.calculateSources(groupSources, settings);
        errors.addAll(calculated.errors());
        LocalDate fulfillment = fulfillmentDate == null ? LocalDate.now(ZoneId.of("Europe/Budapest")) : fulfillmentDate;
        LocalDate due = LocalDate.now(ZoneId.of("Europe/Budapest")).plusDays(settings.getPaymentDeadlineDays());
        return new Preview(null, null, account.getId(), account.getDisplayName(), account.getCompanyName(),
                account.getBillingName(), account.getContactName(), account.getEmail(), account.getTaxNumber(), partner,
                groupSources.isEmpty() ? group.getFirst().getCurrency() : selections.get(group.getFirst().getId()).currency(),
                fulfillment, due, shipmentViews, calculated.items(), calculated.agreedCustomerTotal(),
                calculated.netTotal(), calculated.vatTotal(), calculated.grossTotal(), calculated.invoiceComment(), List.copyOf(errors));
    }

    private Dispatch beginDispatch(UUID id) {
        CustomerInvoice invoice = locked(id);
        if (!("PREPARED".equals(invoice.getStatus()) || "FAILED".equals(invoice.getStatus())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A számlaművelet ebből az állapotból nem indítható.");
        BillingoSettings settings = settings();
        if (!settings.isEnabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "A Billingo-integráció nincs engedélyezve.");
        Account account = accounts.findByIdForBillingUpdate(invoice.getAccount().getId()).orElseThrow();
        if (account.isCustomerBillingExcluded()) throw new ResponseStatusException(HttpStatus.CONFLICT, "A fiók számlázásból kizárt.");
        BillingoPartnerService.PartnerSnapshot currentPartner = partners.validate(account);
        BillingoPartnerService.PartnerSnapshot frozen = read(invoice.getPartnerSnapshot(), BillingoPartnerService.PartnerSnapshot.class);
        if (!currentPartner.equals(frozen)) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "A partner számlázási adatai megváltoztak; készíts új előnézetet.");
        List<CustomerInvoiceDhlLine> exactLines = lineReservations.findByInvoiceId(invoice.getId());
        if (exactLines.isEmpty()) {
            for (CustomerInvoiceShipment allocation : invoice.getShipments()) {
                if (allocation.getBillingSnapshot() == null || !allocation.getBillingSnapshot().usesNetPricingBasis())
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "A korábbi számlaművelethez nincs pontos, nettó DHL-sorallokáció; kézi felülvizsgálat szükséges.");
            }
        } else if (exactLines.stream().anyMatch(value -> !"RESERVED".equals(value.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A számlaművelet DHL költségei már felhasználásra kerültek.");
        }
        invoice.dispatching();
        return dispatch(invoice, account.getBillingoPartnerId());
    }
    private Dispatch dispatchForReconciliation(UUID id) {
        CustomerInvoice invoice = locked(id);
        if (!"RECONCILIATION_REQUIRED".equals(invoice.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return dispatch(invoice, invoice.getBillingoPartnerId());
    }
    private Dispatch dispatch(CustomerInvoice invoice, Long partnerId) {
        FrozenSettings settings = read(invoice.getSettingsJson(), FrozenSettings.class);
        return new Dispatch(invoice.getId(), invoice.getAccount().getId(), invoice.getVendorId(), invoice.getCurrency(),
                invoice.getFulfillmentDate(), invoice.getDueDate(), invoice.getItemsJson(), settings.documentBlockId(),
                settings.bankAccountId(), settings.paymentMethod(), settings.language(), settings.automaticEmail(),
                invoice.getInvoiceComment(), partnerId);
    }
    private ObjectNode documentRequest(Dispatch dispatch, long partnerId) {
        ObjectNode body = json.createObjectNode(); body.put("vendor_id", dispatch.vendorId()); body.put("partner_id", partnerId);
        body.put("block_id", dispatch.blockId()); if (dispatch.bankAccountId() != null) body.put("bank_account_id", dispatch.bankAccountId());
        body.put("type", "invoice"); body.put("fulfillment_date", dispatch.fulfillmentDate().toString());
        body.put("due_date", dispatch.dueDate().toString()); body.put("payment_method", dispatch.paymentMethod());
        body.put("language", dispatch.language()); body.put("currency", dispatch.currency()); body.put("electronic", true); body.put("paid", false);
        if (dispatch.invoiceComment() != null && !dispatch.invoiceComment().isBlank()) body.put("comment", dispatch.invoiceComment());
        var target = body.putArray("items");
        for (CustomerInvoiceCalculator.InvoiceItem item : readItems(dispatch.itemsJson())) {
            ObjectNode node = target.addObject(); node.put("name", item.description()); node.put("unit_price", item.agreedAmount());
            node.put("unit_price_type", item.unitPriceType()); node.put("quantity", 1); node.put("unit", "db"); node.put("vat", item.vatCode());
        }
        return body;
    }
    private InvoiceView completeIssued(UUID invoiceId, UUID adminId, Long fallbackPartnerId, JsonNode response) {
        long documentId = response.path("id").asLong(0); String number = response.path("invoice_number").asText(null);
        LocalDate issueDate = date(response.path("invoice_date").asText(null));
        if (documentId <= 0 || number == null) { markFailed(invoiceId, "A Billingo válasza nem tartalmaz teljes számlaazonosítást.", true); throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "A Billingo válasza bizonytalan."); }
        InvoiceView view = transactions.execute(status -> {
            CustomerInvoice invoice = locked(invoiceId);
            long partnerId = response.path("partner").path("id").asLong(fallbackPartnerId == null ? 0 : fallbackPartnerId);
            invoice.issued(partnerId, documentId, number, issueDate == null ? LocalDate.now(ZoneId.of("Europe/Budapest")) : issueDate);
            lineReservations.findByInvoiceId(invoiceId).forEach(CustomerInvoiceDhlLine::billed);
            for (CustomerInvoiceShipment allocation : invoice.getShipments()) {
                allocation.getShipment().invoice();
                if (allocation.getBillingSnapshot() != null) allocation.getBillingSnapshot().billed(adminId);
            }
            return view(invoice);
        });
        Boolean automaticEmail = transactions.execute(status -> read(locked(invoiceId).getSettingsJson(), FrozenSettings.class).automaticEmail());
        if (Boolean.TRUE.equals(automaticEmail)) try { return sendEmail(invoiceId); } catch (ResponseStatusException ignored) {}
        return view;
    }
    private void markFailed(UUID id, String error, boolean uncertain) { transactions.executeWithoutResult(status -> {
        CustomerInvoice invoice = locked(id);
        if ("RECONCILIATION_REQUIRED".equals(invoice.getStatus())) return;
        if (uncertain) invoice.uncertain(error); else invoice.failed(error);
    }); }
    private EmailDispatch beginEmail(UUID id) {
        CustomerInvoice invoice = locked(id);
        if (!"ISSUED".equals(invoice.getStatus()) || invoice.getBillingoDocumentId() == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Csak kiállított Billingo számla küldhető.");
        if ("SENT".equals(invoice.getEmailStatus()) || "SENDING".equals(invoice.getEmailStatus()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A számla e-mail küldése már megtörtént vagy folyamatban van.");
        invoice.emailSending(); return new EmailDispatch(invoice.getBillingoDocumentId(), invoice.getAccount().getEmail());
    }
    private CustomerInvoice locked(UUID id) { return invoices.findByIdForUpdate(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)); }
    private BillingoSettings settings() { return settingsRepository.findById((short) 1).orElseThrow(); }
    private InvoiceView view(CustomerInvoice invoice) { return new InvoiceView(invoice.getId(), invoice.getAccount().getId(), invoice.getAccount().getCompanyName(),
            invoice.getInvoiceNumber(), invoice.getIssueDate(), invoice.getFulfillmentDate(), invoice.getDueDate(), invoice.getShipments().size(),
            invoice.getNetTotal(), invoice.getVatTotal(), invoice.getGrossTotal(), invoice.getAgreedCustomerTotal(), invoice.getCurrency(),
            invoice.getStatus(), invoice.getEmailStatus(), invoice.getSafeError(), invoice.getShipments().stream().map(a ->
                    new ShipmentReference(a.getShipment().getId(), a.getShipment().getMasterTrackingNumber())).toList()); }
    @EventListener(ApplicationReadyEvent.class) @Transactional
    public void recoverInterruptedOperations() { invoices.findByStatus("DISPATCHING").forEach(invoice -> invoice.uncertain("A kiállítás közben az alkalmazás újraindult; Billingo-egyeztetés szükséges.")); }

    private List<CustomerBillingBreakdownService.Item> read(String value) { try { return json.readValue(value, new TypeReference<>() {}); } catch (Exception e) { throw new IllegalStateException(e); } }
    private List<CustomerInvoiceCalculator.InvoiceItem> readItems(String value) { try { return json.readValue(value, new TypeReference<>() {}); } catch (Exception e) { throw new IllegalStateException(e); } }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException(e); } }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static CustomerInvoiceCalculator.Source source(IncrementalBillingService.Selection selection) {
        return new CustomerInvoiceCalculator.Source(selection.items(), selection.parameters(),
                selection.shipment().getMasterTrackingNumber(), selection.netTotal());
    }
    private static String reference(Shipment s) { return s.getMasterTrackingNumber() == null ? s.getId().toString() : s.getMasterTrackingNumber(); }
    private static ResponseStatusException bad(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
    private static String safe(Throwable e) { return e instanceof BillingoClient.BillingoException ? e.getMessage() : "A Billingo-művelet nem sikerült."; }
    private static LocalDate date(String value) { try { return value == null || value.isBlank() ? null : LocalDate.parse(value.substring(0, 10)); } catch (Exception e) { return null; } }

    private record Key(UUID accountId, String currency) {}
    private record Dispatch(UUID invoiceId, UUID accountId, String vendorId, String currency, LocalDate fulfillmentDate,
                            LocalDate dueDate, String itemsJson, Long blockId, Long bankAccountId, String paymentMethod,
                            String language, boolean automaticEmail, String invoiceComment, Long knownPartnerId) {}
    private record EmailDispatch(long documentId, String email) {}
    public record FrozenSettings(Long documentBlockId, Long bankAccountId, String paymentMethod, String language,
                                 boolean automaticEmail, String unitPriceType) {
        static FrozenSettings from(BillingoSettings settings) { return new FrozenSettings(settings.getDocumentBlockId(),
                settings.getBankAccountId(), settings.getPaymentMethod(), settings.getLanguage(),
                settings.isAutomaticEmail(), settings.getUnitPriceType()); }
    }
    public record ShipmentPreview(UUID id, String trackingNumber, LocalDate shipmentDate, BigDecimal total,
                                  String currency, List<CustomerBillingBreakdownService.Item> items, String billingProgressStatus) {}
    public record Preview(UUID invoiceId, String vendorId, UUID accountId, String customerDisplayName,
                          String company, String billingName, String contactName, String email, String taxNumber,
                          BillingoPartnerService.PartnerSnapshot partner, String currency,
                          LocalDate fulfillmentDate, LocalDate dueDate, List<ShipmentPreview> shipments,
                          List<CustomerInvoiceCalculator.InvoiceItem> items, BigDecimal agreedCustomerTotal,
                          BigDecimal netTotal, BigDecimal vatTotal, BigDecimal grossTotal, String invoiceComment,
                          List<String> errors) {
        Preview withInvoiceId(UUID id, String vendor) { return new Preview(id, vendor, accountId, customerDisplayName,
                company, billingName, contactName, email, taxNumber, partner, currency,
                fulfillmentDate, dueDate, shipments, items, agreedCustomerTotal, netTotal, vatTotal, grossTotal,
                invoiceComment, errors); }
    }
    public record CustomerAllocation(List<CustomerInvoiceCalculator.InvoiceItem> items, BigDecimal netTotal,
                                     BigDecimal vatTotal, BigDecimal grossTotal, List<UUID> dhlLineIds,
                                     boolean shipmentMarkupApplied, boolean ddMarkupApplied) {
        public CustomerAllocation(List<CustomerInvoiceCalculator.InvoiceItem> items, BigDecimal netTotal,
                                  BigDecimal vatTotal, BigDecimal grossTotal) {
            this(items, netTotal, vatTotal, grossTotal, List.of(), false, false);
        }
    }
    public record ShipmentReference(UUID id, String trackingNumber) {}
    public record InvoiceView(UUID id, UUID accountId, String company, String invoiceNumber, LocalDate issueDate,
                              LocalDate fulfillmentDate, LocalDate dueDate, int shipmentCount, BigDecimal netTotal,
                              BigDecimal vatTotal, BigDecimal grossTotal, BigDecimal agreedCustomerTotal,
                              String currency, String status, String emailStatus, String error,
                              List<ShipmentReference> shipments) {}
}
