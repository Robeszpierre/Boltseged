package hu.boltseged.billing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

@Service
public class CustomerBillingPortalService {
    private final ShipmentRepository shipments;
    private final ShipmentBillingSnapshotRepository snapshots;
    private final CustomerBillingBreakdownService breakdownService;
    private final CustomerInvoiceRepository invoices;
    private final CustomerInvoiceShipmentRepository allocations;
    private final BillingReconciliationService reconciliation;
    private final IncrementalBillingService incrementalBilling;
    private final BillingoSettingsRepository settings;
    private final CustomerInvoiceCalculator invoiceCalculator;
    private final ObjectMapper json;

    public CustomerBillingPortalService(ShipmentRepository shipments, ShipmentBillingSnapshotRepository snapshots,
                                        CustomerBillingBreakdownService breakdownService,
                                        CustomerInvoiceRepository invoices,
                                        CustomerInvoiceShipmentRepository allocations,
                                        BillingReconciliationService reconciliation,
                                        IncrementalBillingService incrementalBilling,
                                        BillingoSettingsRepository settings,
                                        CustomerInvoiceCalculator invoiceCalculator, ObjectMapper json) {
        this.shipments = shipments; this.snapshots = snapshots; this.breakdownService = breakdownService;
        this.invoices = invoices; this.allocations = allocations; this.reconciliation = reconciliation;
        this.incrementalBilling = incrementalBilling;
        this.settings = settings; this.invoiceCalculator = invoiceCalculator; this.json = json;
    }

    @Transactional
    public Page<ShipmentBillingRow> shipmentPage(Account account, LocalDate from, LocalDate to, String tracking,
                                                  String billingStatus, Pageable pageable) {
        Specification<Shipment> spec = shipmentSpec(account.getId(), from, to, tracking);
        if (billingStatus == null || billingStatus.isBlank()) return mapPage(account, shipments.findAll(spec, pageable));
        List<ShipmentBillingRow> filtered = map(account, shipments.findAll(spec)).stream()
                .filter(row -> billingStatus.equalsIgnoreCase(row.billingStatus())).toList();
        int start = Math.min((int) pageable.getOffset(), filtered.size());
        int end = Math.min(start + pageable.getPageSize(), filtered.size());
        return new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
    }

    @Transactional
    public ShipmentBillingDetail shipmentDetail(Account account, UUID shipmentId) {
        Shipment shipment = shipments.findDetailedById(shipmentId)
                .filter(value -> value.getAccount().getId().equals(account.getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<UUID, ShipmentBillingSnapshot> snapshotMap = snapshotMap(List.of(shipment));
        Map<UUID, CustomerBillingBreakdown> breakdownMap = breakdownMap(snapshotMap.values());
        List<CustomerInvoiceShipment> issuedAllocations = allocations.findAllByShipmentId(shipmentId).stream()
                .filter(value -> "ISSUED".equals(value.getInvoice().getStatus()))
                .sorted(Comparator.comparing(CustomerBillingPortalService::invoiceTime).reversed()).toList();
        IncrementalBillingService.Selection selection = incrementalBilling.selectAll(List.of(shipment)).get(shipmentId);
        CustomerBillingBreakdown breakdown = breakdownMap.get(shipmentId);
        List<IssuedInvoiceAllocation> issued = issuedAllocations.stream().map(allocation -> {
            CustomerPrice price = issuedPrice(breakdown, allocation, issuedAllocations.size() == 1);
            return new IssuedInvoiceAllocation(invoiceSummary(allocation.getInvoice()), price.items(),
                    price.netTotal(), price.vatTotal(), price.grossTotal());
        }).toList();
        CustomerPrice issuedTotal = total(issued.stream().map(value -> new CustomerPrice(
                value.items(), value.netTotal(), value.vatTotal(), value.grossTotal())).toList());
        CustomerPrice pending = selection != null && selection.billable() ? customerPrice(selection) : CustomerPrice.empty();
        ShipmentBillingRow row = row(account, shipment, issuedAllocations, selection);
        return new ShipmentBillingDetail(row, origin(shipment), issuedTotal.items(),
                breakdownService.parametersFromImportedData(shipment),
                issuedAllocations.stream().map(value -> invoiceSummary(value.getInvoice())).toList(),
                issued, pending.items(), pending.netTotal(), pending.vatTotal(), pending.grossTotal(),
                issuedTotal.netTotal(), issuedTotal.vatTotal(), issuedTotal.grossTotal());
    }

    @Transactional
    public Summary summary(Account account, LocalDate from, LocalDate to) {
        List<Shipment> source = shipments.findAll(shipmentSpec(account.getId(), from, to, null));
        List<ShipmentBillingRow> rows = map(account, source);
        Map<String, MutableSummary> byCurrency = new TreeMap<>();
        rows.forEach(row -> {
            MutableSummary value = byCurrency.computeIfAbsent(row.currency(), ignored -> new MutableSummary(row.currency()));
            if (("UNBILLED".equals(row.billingStatus()) || "NEW_UNBILLED_COSTS".equals(row.billingStatus()))
                    && row.finalCustomerPrice() != null) value.awaiting = value.awaiting.add(row.finalCustomerPrice());
            else if ("UNBILLED".equals(row.billingStatus())) value.estimated = value.estimated.add(nvl(row.estimatedCustomerPrice()));
        });
        if (!source.isEmpty()) allocations.findByShipmentIdIn(source.stream().map(Shipment::getId).toList()).stream()
                .filter(value -> "ISSUED".equals(value.getInvoice().getStatus()))
                .forEach(value -> {
                    CustomerPrice price = customerPrice(value.getBreakdown(), value);
                    String currency = value.getInvoice().getCurrency();
                    MutableSummary total = byCurrency.computeIfAbsent(currency, ignored -> new MutableSummary(currency));
                    total.invoiced = total.invoiced.add(nvl(price.netTotal()));
                });
        return new Summary(byCurrency.values().stream().map(MutableSummary::view).toList());
    }

    @Transactional(readOnly = true)
    public Page<CustomerInvoiceService.InvoiceView> invoicePage(Account account, Pageable pageable) {
        return invoices.findByAccountIdAndStatusOrderByCreatedAtDesc(account.getId(), "ISSUED", pageable).map(this::invoiceView);
    }

    @Transactional(readOnly = true)
    public InvoiceDetail invoiceDetail(Account account, UUID invoiceId) {
        CustomerInvoice invoice = invoice(account, invoiceId);
        List<InvoiceShipment> shipmentRows = invoice.getShipments().stream().map(allocation -> {
            CustomerPrice price = customerPrice(allocation.getBreakdown(), allocation);
            CustomerBillingBreakdownService.Parameters parameters = breakdownService
                    .parametersFromImportedData(allocation.getShipment());
            return new InvoiceShipment(allocation.getShipment().getId(), allocation.getShipment().getMasterTrackingNumber(),
                    allocation.getShipment().getShipDate(), price.netTotal(), price.vatTotal(), price.grossTotal(),
                    allocation.getShipment().getCurrency(), price.items(), parameters);
        }).toList();
        return new InvoiceDetail(invoiceView(invoice), shipmentRows);
    }

    @Transactional(readOnly = true)
    public byte[] invoiceCsv(Account account, UUID invoiceId) {
        InvoiceDetail detail = invoiceDetail(account, invoiceId);
        StringBuilder out = new StringBuilder("Követési szám;Feladás dátuma;DHL szolgáltatás;Incoterm;Csomagok száma;Bejelentett össztömeg (kg);Bejelentett méretek (cm);DHL által mért tömeg (kg);DHL által számított térfogatsúly (kg);DHL számlázási tömeg (kg);Alap fuvardíj nettó;Kiegészítő szolgáltatások;Kiegészítő szolgáltatások nettó;Fuvardíj összesen nettó;Import/export vám nettó;Egyéb import hatósági díjak nettó;Import ÁFA nettó;DD kezelés nettó;Személyre szabott vámügyintézés nettó;Vámraktározás nettó;Egyéb költség nettó;Nettó összesen;ÁFA;Bruttó összesen;Pénznem;Számlaszám\n");
        for (InvoiceShipment shipment : detail.shipments()) {
            Map<String, BigDecimal> amounts = new HashMap<>();
            shipment.items().forEach(item -> amounts.merge(item.category(), item.netAmount(), BigDecimal::add));
            BigDecimal weight = shipment.parameters().packages().stream().map(CustomerBillingBreakdownService.PackageParameter::declaredWeight).reduce(BigDecimal.ZERO, BigDecimal::add);
            String dimensions = shipment.parameters().packages().stream().map(p -> decimal(p.length()) + " × "
                    + decimal(p.width()) + " × " + decimal(p.height())).reduce((a,b) -> a + " | " + b).orElse("");
            BigDecimal baseFreight = nvl(amounts.get("FREIGHT"));
            BigDecimal supplements = nvl(amounts.get("FREIGHT_SURCHARGE"));
            BigDecimal totalFreight = baseFreight.add(supplements);
            BigDecimal customs = nvl(amounts.get("CUSTOMS_DUTY"));
            BigDecimal regulatoryFees = nvl(amounts.get("IMPORT_REGULATORY_FEES"));
            BigDecimal importTax = nvl(amounts.get("IMPORT_VAT"));
            BigDecimal dd = nvl(amounts.get("DD_HANDLING"));
            BigDecimal personalizedClearance = nvl(amounts.get("CUSTOMS_PERSONALIZED_CLEARANCE"));
            BigDecimal customsWarehousing = nvl(amounts.get("CUSTOMS_WAREHOUSING"));
            BigDecimal other = nvl(shipment.netTotal()).subtract(totalFreight).subtract(customs)
                    .subtract(regulatoryFees).subtract(importTax).subtract(dd)
                    .subtract(personalizedClearance).subtract(customsWarehousing);
            String supplementDetails = shipment.items().stream().filter(item -> "FREIGHT_SURCHARGE".equals(item.category()))
                    .map(item -> customerServiceName(item.description()) + ": " + decimal(item.netAmount()) + " " + shipment.currency())
                    .reduce((left, right) -> left + " | " + right).orElse("");
            out.append(csv(shipment.trackingNumber())).append(';').append(hungarianDate(shipment.shipmentDate())).append(';')
                    .append(csv(productName(shipment.parameters().service()))).append(';').append(csv(shipment.parameters().incoterm())).append(';')
                    .append(shipment.parameters().packageCount()).append(';').append(decimal(weight)).append(';').append(csv(dimensions)).append(';')
                    .append(decimal(shipment.parameters().measuredWeight())).append(';')
                    .append(decimal(shipment.parameters().volumetricWeight())).append(';')
                    .append(decimal(shipment.parameters().chargeableWeight())).append(';')
                    .append(decimal(baseFreight)).append(';').append(csv(supplementDetails)).append(';')
                    .append(decimal(supplements)).append(';').append(decimal(totalFreight)).append(';')
                    .append(decimal(customs)).append(';').append(decimal(regulatoryFees)).append(';').append(decimal(importTax)).append(';')
                    .append(decimal(dd)).append(';').append(decimal(personalizedClearance)).append(';')
                    .append(decimal(customsWarehousing)).append(';').append(decimal(other)).append(';')
                    .append(decimal(shipment.netTotal())).append(';').append(decimal(shipment.vatTotal())).append(';')
                    .append(decimal(shipment.grossTotal())).append(';').append(csv(shipment.currency())).append(';')
                    .append(csv(detail.invoice().invoiceNumber())).append('\n');
        }
        return ("\uFEFF" + out).getBytes(StandardCharsets.UTF_8);
    }

    private Page<ShipmentBillingRow> mapPage(Account account, Page<Shipment> page) {
        return new PageImpl<>(map(account, page.getContent()), page.getPageable(), page.getTotalElements());
    }
    private List<ShipmentBillingRow> map(Account account, List<Shipment> source) {
        if (source.isEmpty()) return List.of();
        Map<UUID, List<CustomerInvoiceShipment>> allocationMap = new HashMap<>();
        allocations.findByShipmentIdIn(source.stream().map(Shipment::getId).toList()).forEach(value -> {
            if ("ISSUED".equals(value.getInvoice().getStatus()))
                allocationMap.computeIfAbsent(value.getShipment().getId(), ignored -> new ArrayList<>()).add(value);
        });
        Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAll(source);
        return source.stream().map(s -> row(account, s,
                allocationMap.getOrDefault(s.getId(), List.of()), selections.get(s.getId()))).toList();
    }
    private Map<UUID, ShipmentBillingSnapshot> snapshotMap(List<Shipment> source) {
        Map<UUID, ShipmentBillingSnapshot> result = new HashMap<>();
        if (!source.isEmpty()) snapshots.findByShipmentIdIn(source.stream().map(Shipment::getId).toList()).forEach(s -> result.put(s.getShipment().getId(), s));
        return result;
    }
    private Map<UUID, CustomerBillingBreakdown> breakdownMap(Collection<ShipmentBillingSnapshot> source) {
        Map<UUID, CustomerBillingBreakdown> result = new HashMap<>();
        source.forEach(snapshot -> {
            try { CustomerBillingBreakdown value = breakdownService.ensure(snapshot); result.put(value.getShipment().getId(), value); }
            catch (IllegalStateException ignored) { /* Historical gross snapshots remain visible without reconstruction. */ }
        });
        return result;
    }
    private ShipmentBillingRow row(Account account, Shipment shipment,
                                   List<CustomerInvoiceShipment> issuedAllocations,
                                   IncrementalBillingService.Selection selection) {
        String status = account.isCustomerBillingExcluded() ? "NON_BILLABLE"
                : selection == null ? "RECONCILING" : selection.state();
        CustomerPrice pending = selection == null || !selection.billable()
                ? CustomerPrice.empty() : customerPrice(selection);
        CustomerBillingBreakdown breakdown = issuedAllocations.stream().map(CustomerInvoiceShipment::getBreakdown)
                .filter(Objects::nonNull).findFirst().orElse(null);
        CustomerPrice issued = total(issuedAllocations.stream()
                .map(allocation -> issuedPrice(breakdown, allocation, issuedAllocations.size() == 1)).toList());
        List<InvoiceSummary> invoiceSummaries = issuedAllocations.stream()
                .sorted(Comparator.comparing(CustomerBillingPortalService::invoiceTime))
                .map(value -> invoiceSummary(value.getInvoice())).toList();
        InvoiceSummary latest = invoiceSummaries.isEmpty() ? null : invoiceSummaries.getLast();
        return new ShipmentBillingRow(shipment.getId(), shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                destination(shipment), shipment.getDhlProductCode(), incoterm(shipment), shipment.getPackages().size(),
                shipment.getCustomerPrice(), issued.netTotal(), issued.vatTotal(), issued.grossTotal(), shipment.getCurrency(), status,
                latest == null ? null : latest.invoiceNumber(), latest == null ? null : latest.id(),
                pending.netTotal(), pending.vatTotal(), pending.grossTotal(), invoiceSummaries);
    }
    private CustomerInvoice invoice(Account account, UUID id) {
        return invoices.findDetailedById(id).filter(value -> value.getAccount().getId().equals(account.getId()) && "ISSUED".equals(value.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    private CustomerInvoiceService.InvoiceView invoiceView(CustomerInvoice invoice) {
        return new CustomerInvoiceService.InvoiceView(invoice.getId(), invoice.getAccount().getId(), invoice.getAccount().getCompanyName(),
                invoice.getInvoiceNumber(), invoice.getIssueDate(), invoice.getFulfillmentDate(), invoice.getDueDate(), invoice.getShipments().size(),
                invoice.getNetTotal(), invoice.getVatTotal(), invoice.getGrossTotal(), invoice.getAgreedCustomerTotal(), invoice.getCurrency(),
                invoice.getStatus(), invoice.getEmailStatus(), null, invoice.getShipments().stream().map(a ->
                new CustomerInvoiceService.ShipmentReference(a.getShipment().getId(), a.getShipment().getMasterTrackingNumber())).toList());
    }
    private InvoiceSummary invoiceSummary(CustomerInvoice invoice) { return new InvoiceSummary(invoice.getId(), invoice.getInvoiceNumber(), invoice.getIssueDate(), invoice.getDueDate()); }
    private CustomerInvoiceShipment latestIssuedAllocation(List<CustomerInvoiceShipment> source) {
        return source.stream().filter(value -> "ISSUED".equals(value.getInvoice().getStatus()))
                .max(Comparator.comparing(CustomerBillingPortalService::invoiceTime)).orElse(null);
    }
    private static java.time.Instant invoiceTime(CustomerInvoiceShipment value) {
        return value.getInvoice().getIssuedAt() == null ? value.getInvoice().getCreatedAt() : value.getInvoice().getIssuedAt();
    }
    private List<CustomerBillingBreakdownService.Item> items(CustomerBillingBreakdown value) { return read(value.getItemsJson(), new TypeReference<>() {}); }
    private CustomerPrice issuedPrice(CustomerBillingBreakdown breakdown, CustomerInvoiceShipment allocation,
                                      boolean allowHistoricalFallback) {
        Optional<CustomerPrice> frozen = frozenCustomerPrice(allocation);
        if (frozen.isPresent()) return frozen.get();
        return allowHistoricalFallback ? customerPrice(breakdown, allocation) : CustomerPrice.empty();
    }
    private Optional<CustomerPrice> frozenCustomerPrice(CustomerInvoiceShipment allocation) {
        if (allocation == null || allocation.getAllocationJson() == null || allocation.getAllocationJson().isBlank())
            return Optional.empty();
        try {
            CustomerInvoiceService.CustomerAllocation frozen = read(allocation.getAllocationJson(), CustomerInvoiceService.CustomerAllocation.class);
            List<CustomerPriceItem> frozenItems = frozen.items().stream().map(CustomerPriceItem::from).toList();
            List<DhlInvoiceShipmentLine> exactLines = breakdownService.importedLines(
                    allocation.getShipment().getId(), frozen.dhlLineIds());
            return Optional.of(new CustomerPrice(itemizeFreight(frozenItems, exactLines),
                    frozen.netTotal(), frozen.vatTotal(), frozen.grossTotal()));
        } catch (IllegalStateException ignored) {
            return Optional.empty();
        }
    }
    private CustomerPrice customerPrice(CustomerBillingBreakdown breakdown, CustomerInvoiceShipment allocation) {
        Optional<CustomerPrice> frozen = frozenCustomerPrice(allocation);
        if (frozen.isPresent()) return frozen.get();
        // A single older allocation may use its historical snapshot; never repeat that fallback across multiple invoices.
        if (breakdown == null) return CustomerPrice.empty();
        Optional<BillingoSettings> current = settings.findById((short) 1);
        if (current.isPresent()) {
            CustomerInvoiceCalculator.Result calculated = invoiceCalculator.calculate(List.of(breakdown), current.get());
            if (calculated.errors().isEmpty()) return new CustomerPrice(calculated.items().stream().map(CustomerPriceItem::from).toList(),
                    calculated.netTotal(), calculated.vatTotal(), calculated.grossTotal());
        }
        return netOnlyCustomerPrice(breakdown);
    }

    private static CustomerPrice total(List<CustomerPrice> prices) {
        List<CustomerPrice> available = prices.stream().filter(price -> price.netTotal() != null).toList();
        if (available.isEmpty()) return CustomerPrice.empty();
        List<CustomerPriceItem> items = available.stream().flatMap(price -> price.items().stream()).toList();
        BigDecimal net = available.stream().map(CustomerPrice::netTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal vat = available.stream().map(CustomerPrice::vatTotal).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal gross = available.stream().map(CustomerPrice::grossTotal).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean hasVat = available.stream().allMatch(price -> price.vatTotal() != null);
        boolean hasGross = available.stream().allMatch(price -> price.grossTotal() != null);
        return new CustomerPrice(items, net, hasVat ? vat : null, hasGross ? gross : null);
    }
    private CustomerPrice customerPrice(IncrementalBillingService.Selection selection) {
        Optional<BillingoSettings> current = settings.findById((short) 1);
        if (current.isEmpty()) return new CustomerPrice(itemizeFreight(selection.items().stream()
                .map(item -> new CustomerPriceItem(item.category(), item.description(), item.amount(), null, null)).toList(),
                selection.lines()),
                selection.netTotal(), null, null);
        CustomerInvoiceCalculator.Result calculated = invoiceCalculator.calculateSources(List.of(
                new CustomerInvoiceCalculator.Source(selection.items(), selection.parameters(),
                        selection.shipment().getMasterTrackingNumber(), selection.netTotal())), current.get());
        if (!calculated.errors().isEmpty()) return CustomerPrice.empty();
        return new CustomerPrice(itemizeFreight(calculated.items().stream().map(CustomerPriceItem::from).toList(),
                        selection.lines()),
                calculated.netTotal(), calculated.vatTotal(), calculated.grossTotal());
    }

    static List<CustomerPriceItem> itemizeFreight(List<CustomerPriceItem> source,
                                                  List<DhlInvoiceShipmentLine> lines) {
        CustomerPriceItem freight = source.stream().filter(item -> "FREIGHT".equals(item.category())).findFirst().orElse(null);
        if (freight == null) return source;
        Map<String, BigDecimal> supplements = new LinkedHashMap<>();
        lines.stream().filter(line -> "FREIGHT".equals(line.getLineClassification()))
                .flatMap(line -> line.getCharges().stream()).forEach(charge -> {
                    BigDecimal amount = nvl(charge.getCharge()).subtract(nvl(charge.getDiscount()));
                    if (amount.signum() == 0) return;
                    String description = charge.getName() == null || charge.getName().isBlank()
                            ? charge.getCode() : charge.getName();
                    if (description != null && !description.isBlank()) supplements.merge(description.trim(), amount, BigDecimal::add);
                });
        supplements.entrySet().removeIf(entry -> entry.getValue().signum() == 0);
        if (supplements.isEmpty()) return source;
        BigDecimal supplementNet = supplements.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal baseNet = freight.netAmount().subtract(supplementNet);
        if (baseNet.signum() < 0) return source;

        BigDecimal allocatedVat = BigDecimal.ZERO;
        List<CustomerPriceItem> split = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> entry : supplements.entrySet()) {
            BigDecimal vat = proportionalVat(entry.getValue(), freight);
            if (vat != null) allocatedVat = allocatedVat.add(vat);
            split.add(new CustomerPriceItem("FREIGHT_SURCHARGE", entry.getKey(), money(entry.getValue()), vat,
                    vat == null ? null : money(entry.getValue().add(vat))));
        }
        BigDecimal baseVat = freight.vatAmount() == null ? null : money(freight.vatAmount().subtract(allocatedVat));
        CustomerPriceItem customerBase = new CustomerPriceItem("FREIGHT", freight.description(), money(baseNet), baseVat,
                baseVat == null ? null : money(baseNet.add(baseVat)));
        List<CustomerPriceItem> result = new ArrayList<>();
        for (CustomerPriceItem item : source) {
            if (item == freight) {
                result.add(customerBase);
                result.addAll(split);
            } else result.add(item);
        }
        return List.copyOf(result);
    }

    private static BigDecimal proportionalVat(BigDecimal net, CustomerPriceItem freight) {
        if (freight.vatAmount() == null || freight.netAmount() == null || freight.netAmount().signum() == 0) return null;
        return money(net.multiply(freight.vatAmount()).divide(freight.netAmount(), 8, java.math.RoundingMode.HALF_UP));
    }
    private static BigDecimal money(BigDecimal value) { return value.setScale(2, java.math.RoundingMode.HALF_UP); }
    private CustomerPrice netOnlyCustomerPrice(CustomerBillingBreakdown breakdown) {
        List<CustomerPriceItem> netOnly = items(breakdown).stream()
                .map(item -> new CustomerPriceItem(item.category(), item.description(), item.amount(), null, null)).toList();
        return new CustomerPrice(netOnly, breakdown.getTotalAmount(), null, null);
    }
    private CustomerBillingBreakdownService.Parameters parameters(CustomerBillingBreakdown value) { return read(value.getParametersJson(), CustomerBillingBreakdownService.Parameters.class); }
    private CustomerBillingBreakdownService.Parameters parametersFromShipment(Shipment shipment) {
        return new CustomerBillingBreakdownService.Parameters(shipment.getMasterTrackingNumber(), shipment.getShipDate(), destination(shipment),
                destinationPostalCode(shipment), shipment.getDhlProductCode(), incoterm(shipment), shipment.getPackages().size(), shipment.getPackages().stream().map(p ->
                new CustomerBillingBreakdownService.PackageParameter(p.getPackageIndex(), p.getWeight(), p.getLength(), p.getWidth(), p.getHeight(), "kg", "cm")).toList(),
                null, null, null, List.of());
    }
    private <T> T read(String value, Class<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException(e); } }
    private <T> T read(String value, TypeReference<T> type) { try { return json.readValue(value, type); } catch (Exception e) { throw new IllegalStateException(e); } }
    private String destination(Shipment shipment) { try { return json.readTree(shipment.getRecipient()).path("countryCode").asText(null); } catch (Exception e) { return null; } }
    private String origin(Shipment shipment) { try { return json.readTree(shipment.getSender()).path("countryCode").asText(null); } catch (Exception e) { return null; } }
    private String destinationPostalCode(Shipment shipment) { try { return json.readTree(shipment.getRecipient()).path("postalCode").asText(null); } catch (Exception e) { return null; } }
    private String incoterm(Shipment shipment) { try { return shipment.getCustoms() == null ? null : json.readTree(shipment.getCustoms()).path("incoterm").asText(null); } catch (Exception e) { return null; } }
    private Specification<Shipment> shipmentSpec(UUID accountId, LocalDate from, LocalDate to, String tracking) {
        return (root, query, cb) -> { List<Predicate> filters = new ArrayList<>(); filters.add(cb.equal(root.get("account").get("id"), accountId));
            if (from != null) filters.add(cb.greaterThanOrEqualTo(root.get("shipDate"), from));
            if (to != null) filters.add(cb.lessThanOrEqualTo(root.get("shipDate"), to));
            if (tracking != null && !tracking.isBlank()) filters.add(cb.like(cb.lower(root.get("masterTrackingNumber")), "%" + tracking.trim().toLowerCase(Locale.ROOT) + "%"));
            query.orderBy(cb.desc(root.get("shipDate")), cb.desc(root.get("createdAt"))); return cb.and(filters.toArray(Predicate[]::new)); };
    }
    private static BigDecimal nvl(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }
    private static String csv(String value) {
        String safe = value == null ? "" : value;
        if (!safe.isEmpty() && "=+-@".indexOf(safe.charAt(0)) >= 0) safe = "'" + safe;
        return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
    private static String decimal(BigDecimal value) {
        return value == null ? "" : value.stripTrailingZeros().toPlainString().replace('.', ',');
    }
    private static String hungarianDate(LocalDate value) {
        return value == null ? "" : value.format(java.time.format.DateTimeFormatter.ofPattern("yyyy.MM.dd."));
    }
    private static String productName(String code) {
        return switch (code == null ? "" : code.toUpperCase(Locale.ROOT)) {
            case "P", "U" -> "DHL Express Worldwide";
            case "Y", "T" -> "DHL Express 12:00";
            case "K" -> "DHL Express 9:00";
            case "N" -> "DHL Domestic Express";
            default -> "DHL Express szolgáltatás";
        };
    }
    private static String customerServiceName(String value) {
        String original = value == null ? "" : value.trim();
        String name = original.toUpperCase(Locale.ROOT);
        if (name.contains("FUEL")) return "Üzemanyag-felár";
        if (name.contains("REMOTE")) return "Távoli terület szolgáltatás";
        if (name.contains("SATURDAY")) return "Szombati szolgáltatás";
        if (name.contains("RESIDENTIAL")) return "Lakossági kézbesítés";
        if (name.contains("DEMAND")) return "Keresleti felár";
        if (name.contains("EMERGENCY")) return "Vészhelyzeti felár";
        return original.isBlank() ? "Kiegészítő DHL szolgáltatás" : original;
    }

    private static class MutableSummary { final String currency; BigDecimal estimated = BigDecimal.ZERO, awaiting = BigDecimal.ZERO, invoiced = BigDecimal.ZERO; MutableSummary(String currency) { this.currency = currency; } CurrencySummary view() { return new CurrencySummary(currency, estimated, awaiting, invoiced); } }
    public record ShipmentBillingRow(UUID id, String trackingNumber, LocalDate shipmentDate, String destinationCountry,
                                     String service, String incoterm, int packageCount, BigDecimal estimatedCustomerPrice,
                                     BigDecimal finalCustomerPrice, BigDecimal customerVat, BigDecimal grossCustomerPrice,
                                     String currency, String billingStatus,
                                     String invoiceNumber, UUID invoiceId,
                                     BigDecimal pendingCustomerPrice, BigDecimal pendingCustomerVat,
                                     BigDecimal pendingGrossCustomerPrice, List<InvoiceSummary> invoices) {}
    public record ShipmentBillingDetail(ShipmentBillingRow shipment, String originCountry,
                                        List<CustomerPriceItem> items,
                                        CustomerBillingBreakdownService.Parameters parameters,
                                         List<InvoiceSummary> invoices,
                                         List<IssuedInvoiceAllocation> issuedAllocations,
                                         List<CustomerPriceItem> pendingItems,
                                         BigDecimal pendingNetTotal, BigDecimal pendingVatTotal,
                                         BigDecimal pendingGrossTotal, BigDecimal issuedNetTotal,
                                         BigDecimal issuedVatTotal, BigDecimal issuedGrossTotal) {}
    public record InvoiceSummary(UUID id, String invoiceNumber, LocalDate issueDate, LocalDate dueDate) {}
    public record IssuedInvoiceAllocation(InvoiceSummary invoice, List<CustomerPriceItem> items,
                                          BigDecimal netTotal, BigDecimal vatTotal, BigDecimal grossTotal) {}
    public record InvoiceShipment(UUID id, String trackingNumber, LocalDate shipmentDate, BigDecimal netTotal,
                                  BigDecimal vatTotal, BigDecimal grossTotal, String currency,
                                  List<CustomerPriceItem> items, CustomerBillingBreakdownService.Parameters parameters) {}
    public record InvoiceDetail(CustomerInvoiceService.InvoiceView invoice, List<InvoiceShipment> shipments) {}
    public record CurrencySummary(String currency, BigDecimal estimatedAwaitingReconciliation,
                                  BigDecimal finalizedAwaitingInvoice, BigDecimal invoiced) {}
    public record Summary(List<CurrencySummary> currencies) {}
    public record CustomerPriceItem(String category, String description, BigDecimal netAmount,
                                    BigDecimal vatAmount, BigDecimal grossAmount) {
        static CustomerPriceItem from(CustomerInvoiceCalculator.InvoiceItem item) {
            return new CustomerPriceItem(item.category(), item.description(), item.netAmount(), item.vatAmount(), item.grossAmount());
        }
    }
    private record CustomerPrice(List<CustomerPriceItem> items, BigDecimal netTotal, BigDecimal vatTotal, BigDecimal grossTotal) {
        static CustomerPrice empty() { return new CustomerPrice(List.of(), null, null, null); }
    }
}
