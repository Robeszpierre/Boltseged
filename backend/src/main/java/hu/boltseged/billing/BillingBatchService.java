package hu.boltseged.billing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import hu.boltseged.shipment.*;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class BillingBatchService {
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING");
    private final ShipmentRepository shipments;
    private final IncrementalBillingService incremental;
    private final CustomerInvoiceService invoiceService;
    private final CustomerInvoiceRepository invoices;
    private final BillingBatchRepository batches;
    private final BillingBatchItemRepository items;
    private final BillingoSettingsRepository settings;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public BillingBatchService(ShipmentRepository shipments, IncrementalBillingService incremental,
                               CustomerInvoiceService invoiceService, CustomerInvoiceRepository invoices,
                               BillingBatchRepository batches, BillingBatchItemRepository items,
                               BillingoSettingsRepository settings, ObjectMapper json, TransactionTemplate transactions) {
        this.shipments = shipments; this.incremental = incremental; this.invoiceService = invoiceService;
        this.invoices = invoices; this.batches = batches; this.items = items; this.settings = settings;
        this.json = json; this.transactions = transactions;
    }

    @Transactional
    public BatchView preview(Account admin, LocalDate fulfillmentDate) {
        if (batches.existsByStatusIn(ACTIVE)) throw conflict("Már folyamatban van egy tömeges számlakiállítás.");
        LocalDate date = fulfillmentDate == null ? LocalDate.now(ZoneId.of("Europe/Budapest")) : fulfillmentDate;
        Plan plan = plan(date);
        BillingBatch batch = new BillingBatch(admin, date, plan.automaticEmail(), plan.fingerprint(),
                write(plan.totals()), write(plan.skipped()));
        for (PlannedItem value : plan.items()) {
            BillingBatchItem item = new BillingBatchItem(batch, value.account(), value.preview().currency(),
                    write(value.shipmentIds()), write(value.lineIds()), write(value.preview()),
                    value.preview().netTotal(), value.dhlNet(), value.preview().netTotal().subtract(value.dhlNet()));
            batch.add(item);
        }
        batches.save(batch);
        return view(batch);
    }

    @Transactional
    public BatchView confirm(UUID id) {
        BillingBatch batch = batches.findByIdForUpdate(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!"PREVIEW".equals(batch.getStatus())) throw conflict("Ez az előnézet már nem erősíthető meg.");
        if (batch.getItems().isEmpty()) throw conflict("Nincs kiállítható számla.");
        if (batches.existsByStatusIn(ACTIVE)) throw conflict("Már folyamatban van egy tömeges számlakiállítás.");
        Plan current = plan(batch.getFulfillmentDate());
        if (!batch.getFingerprint().equals(current.fingerprint()))
            throw conflict("A számlázható tételek vagy összegek megváltoztak; frissítsd az előnézetet és erősítsd meg újra.");
        batch.queue();
        try { batches.flush(); } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw conflict("Már folyamatban van egy tömeges számlakiállítás.");
        }
        return view(batch);
    }

    @Transactional(readOnly = true)
    public BatchView get(UUID id) {
        return view(batches.findDetailedById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    @Transactional(readOnly = true)
    public Optional<BatchView> latest() { return batches.findTopByOrderByCreatedAtDesc().map(this::view); }

    @Transactional
    public List<UUID> begin(UUID id) {
        BillingBatch batch = batches.findByIdForUpdate(id).orElseThrow();
        if (!("QUEUED".equals(batch.getStatus()) || "RUNNING".equals(batch.getStatus()))) return List.of();
        batch.running();
        return batch.getItems().stream().filter(item -> Set.of("PENDING", "RUNNING", "RETRY_PENDING").contains(item.getStatus()))
                .map(BillingBatchItem::getId).toList();
    }

    public void processItem(UUID itemId) {
        ItemWork work = transactions.execute(status -> {
            BillingBatchItem item = items.findByIdForUpdate(itemId).orElseThrow();
            if (!("PENDING".equals(item.getStatus()) || "RUNNING".equals(item.getStatus()) || "RETRY_PENDING".equals(item.getStatus()))) return null;
            boolean retryRequested = "RETRY_PENDING".equals(item.getStatus());
            item.running();
            UUID invoiceId = item.getCustomerInvoiceId();
            if (invoiceId == null) {
                invoiceId = invoices.findByBatchItemId(item.getId()).map(CustomerInvoice::getId).orElse(null);
                if (invoiceId != null) item.invoice(invoiceId);
            }
            return new ItemWork(item.getId(), item.getBatch().getId(), item.getBatch().getCreatedBy().getId(),
                    item.getBatch().getFulfillmentDate(), readIds(item.getShipmentIds()), readIds(item.getDhlLineIds()), invoiceId, retryRequested);
        });
        if (work == null) return;
        try {
            UUID invoiceId = work.invoiceId();
            if (invoiceId == null) {
                invoiceId = invoiceService.prepareExact(work.shipmentIds(), work.fulfillmentDate(),
                        new HashSet<>(work.lineIds()), work.itemId());
                UUID savedId = invoiceId;
                transactions.executeWithoutResult(status -> items.findByIdForUpdate(work.itemId()).orElseThrow().invoice(savedId));
            }
            CustomerInvoice invoice = invoices.findById(invoiceId).orElseThrow();
            if ("ISSUED".equals(invoice.getStatus())) { success(work.itemId()); return; }
            if ("RECONCILIATION_REQUIRED".equals(invoice.getStatus()) || "DISPATCHING".equals(invoice.getStatus())) {
                review(work.itemId(), "A Billingo-művelet eredménye bizonytalan; kézi egyeztetés szükséges."); return;
            }
            if ("FAILED".equals(invoice.getStatus()) && !work.retryRequested()) {
                failed(work.itemId(), invoice.getSafeError()); return;
            }
            invoiceService.issue(invoiceId, work.adminId());
            success(work.itemId());
        } catch (RuntimeException error) {
            Optional<CustomerInvoice> invoice = invoices.findByBatchItemId(work.itemId());
            if (invoice.isPresent() && "RECONCILIATION_REQUIRED".equals(invoice.get().getStatus()))
                review(work.itemId(), invoice.get().getSafeError());
            else failed(work.itemId(), safe(error));
        }
    }

    @Transactional
    public void finish(UUID id) {
        BillingBatch batch = batches.findByIdForUpdate(id).orElseThrow();
        long unresolved = batch.getItems().stream().filter(item -> Set.of("PENDING", "RUNNING").contains(item.getStatus())).count();
        if (unresolved > 0) return;
        boolean errors = batch.getItems().stream().anyMatch(item -> !"SUCCEEDED".equals(item.getStatus()));
        batch.finish(errors ? "COMPLETED_WITH_ERRORS" : "COMPLETED");
    }

    public void failUnexpected(UUID itemId, RuntimeException error) { failed(itemId, safe(error)); }

    @Transactional
    public UUID retry(UUID itemId) {
        if (batches.existsByStatusIn(ACTIVE)) throw conflict("Már folyamatban van egy tömeges számlakiállítás.");
        BillingBatchItem item = items.findByIdForUpdate(itemId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!"FAILED".equals(item.getStatus()) || item.getCustomerInvoiceId() == null) throw conflict("Ez a tétel nem próbálható újra biztonságosan.");
        CustomerInvoice invoice = invoices.findById(item.getCustomerInvoiceId()).orElseThrow();
        if (!"FAILED".equals(invoice.getStatus())) throw conflict("Bizonytalan vagy sikeres számla nem állítható ki újra.");
        item.retry(); item.getBatch().running();
        return item.getBatch().getId();
    }

    private Plan plan(LocalDate date) {
        List<Shipment> source = shipments.findAll(Sort.by("createdAt"));
        Map<UUID, IncrementalBillingService.Selection> selected = incremental.selectAll(source);
        List<Skipped> skipped = new ArrayList<>();
        Map<Key, List<Shipment>> groups = new LinkedHashMap<>();
        for (Shipment shipment : source) {
            IncrementalBillingService.Selection selection = selected.get(shipment.getId());
            List<String> reasons = new ArrayList<>();
            if (shipment.getAccount().isCustomerBillingExcluded()) reasons.add("A fiók számlázásból kizárt.");
            if (!"CREATED".equals(shipment.getStatus())) reasons.add("A küldemény nem létrehozott állapotú.");
            if (selection == null || !selection.billable()) {
                if (selection != null) reasons.addAll(selection.errors());
                if (reasons.isEmpty()) reasons.add("Nincs új, számlázható DHL költség.");
            }
            if (!reasons.isEmpty()) {
                skipped.add(Skipped.from(shipment, reasons));
            } else groups.computeIfAbsent(new Key(shipment.getAccount().getId(), selection.currency()), ignored -> new ArrayList<>()).add(shipment);
        }
        List<PlannedItem> planned = new ArrayList<>();
        if (!groups.isEmpty()) {
            List<UUID> candidateIds = groups.values().stream().flatMap(Collection::stream).map(Shipment::getId).toList();
            Map<Key, CustomerInvoiceService.Preview> previews = invoiceService.preview(candidateIds, date).stream()
                    .collect(Collectors.toMap(p -> new Key(p.accountId(), p.currency()), p -> p));
            for (var entry : groups.entrySet()) {
                CustomerInvoiceService.Preview preview = previews.get(entry.getKey());
                if (preview == null || !preview.errors().isEmpty()) {
                    List<String> errors = preview == null ? List.of("Az előnézet nem készíthető el.") : preview.errors();
                    entry.getValue().forEach(s -> skipped.add(Skipped.from(s, errors)));
                    continue;
                }
                Set<UUID> lineIds = new TreeSet<>(); BigDecimal dhlNet = BigDecimal.ZERO;
                for (Shipment shipment : entry.getValue()) {
                    IncrementalBillingService.Selection selection = selected.get(shipment.getId());
                    dhlNet = dhlNet.add(selection.dhlNetCost());
                    selection.lines().forEach(line -> lineIds.add(line.getId()));
                }
                planned.add(new PlannedItem(entry.getValue().getFirst().getAccount(), preview,
                        entry.getValue().stream().map(Shipment::getId).sorted().toList(), List.copyOf(lineIds), dhlNet));
            }
        }
        BillingoSettings configured = settings.findById((short) 1).orElseThrow();
        boolean automaticEmail = configured.isAutomaticEmail();
        List<CurrencyTotal> totals = planned.stream().collect(Collectors.groupingBy(p -> p.preview().currency(), LinkedHashMap::new, Collectors.toList()))
                .entrySet().stream().map(entry -> new CurrencyTotal(entry.getKey(),
                        sum(entry.getValue(), p -> p.preview().netTotal()), sum(entry.getValue(), p -> p.preview().vatTotal()),
                        sum(entry.getValue(), p -> p.preview().grossTotal()), sum(entry.getValue(), PlannedItem::dhlNet),
                        sum(entry.getValue(), p -> p.preview().netTotal().subtract(p.dhlNet())))).toList();
        String settingSignature = configured.isEnabled() + ":" + configured.getDocumentBlockId() + ":"
                + configured.getBankAccountId() + ":" + configured.getPaymentMethod() + ":"
                + configured.getPaymentDeadlineDays() + ":" + configured.getLanguage() + ":"
                + configured.isAutomaticEmail() + ":" + configured.getUnitPriceType() + ":"
                + configured.otherTax();
        String fingerprint = hash(date + "|" + settingSignature + "|" + planned.stream().map(p ->
                p.lineIds() + ":" + p.dhlNet() + ":" + p.preview()).sorted().toList());
        return new Plan(planned, skipped, totals, automaticEmail, fingerprint);
    }

    private BatchView view(BillingBatch batch) {
        List<ItemView> itemViews = batch.getItems().stream().map(item -> {
            CustomerInvoiceService.Preview preview = read(item.getPreviewJson(), CustomerInvoiceService.Preview.class);
            CustomerInvoice invoice = item.getCustomerInvoiceId() == null ? null : invoices.findById(item.getCustomerInvoiceId()).orElse(null);
            Account account = item.getAccount();
            return new ItemView(item.getId(), account.getId(), account.getDisplayName(), account.getCompanyName(),
                    account.getBillingName(), account.getContactName(), account.getEmail(), account.getTaxNumber(),
                    account.isCustomerBillingExcluded(), item.getCurrency(),
                    readIds(item.getShipmentIds()).size(), item.getCustomerNet(), preview.vatTotal(), preview.grossTotal(), item.getDhlNet(), item.getNetMargin(),
                    item.getStatus(), item.getCustomerInvoiceId(), invoice == null ? null : invoice.getInvoiceNumber(), item.getSafeError());
        }).toList();
        long success = itemViews.stream().filter(i -> "SUCCEEDED".equals(i.status())).count();
        long running = itemViews.stream().filter(i -> "RUNNING".equals(i.status())).count();
        long failed = itemViews.stream().filter(i -> "FAILED".equals(i.status())).count();
        long review = itemViews.stream().filter(i -> "REVIEW_REQUIRED".equals(i.status())).count();
        long remaining = itemViews.stream().filter(i -> "PENDING".equals(i.status()) || "RETRY_PENDING".equals(i.status())).count();
        int shipments = batch.getItems().stream().mapToInt(i -> readIds(i.getShipmentIds()).size()).sum();
        int customers = (int) itemViews.stream().map(ItemView::accountId).distinct().count();
        return new BatchView(batch.getId(), batch.getStatus(), batch.getFulfillmentDate(), batch.isAutomaticEmail(),
                customers, itemViews.size(), shipments, success, running, remaining, failed, review,
                read(batch.getTotalsJson(), new TypeReference<List<CurrencyTotal>>() {}),
                read(batch.getSkippedJson(), new TypeReference<List<Skipped>>() {}), itemViews,
                batch.getCreatedAt(), batch.getCompletedAt());
    }

    private void success(UUID id) { transactions.executeWithoutResult(s -> items.findByIdForUpdate(id).orElseThrow().success()); }
    private void failed(UUID id, String error) { transactions.executeWithoutResult(s -> items.findByIdForUpdate(id).orElseThrow().failed(error)); }
    private void review(UUID id, String error) { transactions.executeWithoutResult(s -> items.findByIdForUpdate(id).orElseThrow().review(error)); }
    private static BigDecimal sum(List<PlannedItem> values, java.util.function.Function<PlannedItem, BigDecimal> mapper) { return values.stream().map(mapper).reduce(BigDecimal.ZERO, BigDecimal::add); }
    private List<UUID> readIds(String value) { return read(value, new TypeReference<List<UUID>>() {}); }
    private String write(Object value) { try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalStateException(e); } }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException(e); } }
    private <T> T read(String value, TypeReference<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static String hash(String value) { try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception e) { throw new IllegalStateException(e); } }
    private static String safe(Throwable error) { return error instanceof ResponseStatusException r && r.getReason() != null ? r.getReason() : "A számlakiállítás nem sikerült."; }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT, message); }

    private record Key(UUID accountId, String currency) {}
    private record PlannedItem(Account account, CustomerInvoiceService.Preview preview, List<UUID> shipmentIds, List<UUID> lineIds, BigDecimal dhlNet) {}
    private record Plan(List<PlannedItem> items, List<Skipped> skipped, List<CurrencyTotal> totals, boolean automaticEmail, String fingerprint) {}
    private record ItemWork(UUID itemId, UUID batchId, UUID adminId, LocalDate fulfillmentDate, List<UUID> shipmentIds, List<UUID> lineIds, UUID invoiceId, boolean retryRequested) {}
    public record CurrencyTotal(String currency, BigDecimal net, BigDecimal vat, BigDecimal gross, BigDecimal dhlNet, BigDecimal netMargin) {}
    public record Skipped(UUID shipmentId, UUID accountId, String customerDisplayName, String email,
                          String trackingNumber, List<String> reasons) {
        static Skipped from(Shipment shipment, List<String> reasons) {
            Account account = shipment.getAccount();
            return new Skipped(shipment.getId(), account.getId(), account.getDisplayName(), account.getEmail(),
                    shipment.getMasterTrackingNumber(), List.copyOf(reasons));
        }
    }
    public record ItemView(UUID id, UUID accountId, String customerDisplayName, String company, String billingName,
                           String contactName, String email, String taxNumber, boolean customerBillingExcluded,
                           String currency, int shipmentCount,
                           BigDecimal customerNet, BigDecimal vat, BigDecimal gross, BigDecimal dhlNet, BigDecimal netMargin, String status,
                           UUID invoiceId, String invoiceNumber, String error) {}
    public record BatchView(UUID id, String status, LocalDate fulfillmentDate, boolean automaticEmail,
                            int distinctCustomers, int totalInvoices, int distinctShipments, long succeeded, long inProgress,
                            long remaining, long failed, long reviewRequired, List<CurrencyTotal> totals,
                            List<Skipped> skipped, List<ItemView> items, Instant createdAt, Instant completedAt) {}
}
