package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.Shipment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class IncrementalBillingService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final DhlInvoiceShipmentLineRepository lines;
    private final CustomerInvoiceDhlLineRepository lineAllocations;
    private final CustomerInvoiceShipmentRepository shipmentAllocations;
    private final CustomerBillingBreakdownService breakdowns;
    private final ObjectMapper json;
    private final BigDecimal ddMarkupHuf;

    public IncrementalBillingService(DhlInvoiceShipmentLineRepository lines,
                                     CustomerInvoiceDhlLineRepository lineAllocations,
                                     CustomerInvoiceShipmentRepository shipmentAllocations,
                                     CustomerBillingBreakdownService breakdowns,
                                     ObjectMapper json,
                                     @org.springframework.beans.factory.annotation.Value("${app.billing.dd-markup-huf:1000}") BigDecimal ddMarkupHuf) {
        this.lines = lines;
        this.lineAllocations = lineAllocations;
        this.shipmentAllocations = shipmentAllocations;
        this.breakdowns = breakdowns;
        this.json = json;
        this.ddMarkupHuf = ddMarkupHuf;
    }

    @Transactional(readOnly = true)
    public Map<UUID, Selection> selectAll(Collection<Shipment> shipments) {
        return selectAll(shipments, false);
    }

    public Map<UUID, Selection> selectAllForUpdate(Collection<Shipment> shipments) {
        return selectAll(shipments, true);
    }

    private Map<UUID, Selection> selectAll(Collection<Shipment> source, boolean lock) {
        if (source.isEmpty()) return Map.of();
        List<UUID> ids = source.stream().map(Shipment::getId).toList();
        List<DhlInvoiceShipmentLine> allLines = lock ? lines.findByShipmentIdInForBilling(ids) : lines.findByShipmentIdIn(ids);
        Map<UUID, List<DhlInvoiceShipmentLine>> byShipment = allLines.stream()
                .collect(Collectors.groupingBy(line -> line.getShipment().getId()));
        Map<UUID, List<CustomerInvoiceDhlLine>> lineReservations = lineAllocations.findByShipmentIdIn(ids).stream()
                .collect(Collectors.groupingBy(value -> value.getShipment().getId()));
        Map<UUID, List<CustomerInvoiceShipment>> priorAllocations = shipmentAllocations.findByShipmentIdIn(ids).stream()
                .collect(Collectors.groupingBy(value -> value.getShipment().getId()));
        Map<UUID, Selection> result = new LinkedHashMap<>();
        for (Shipment shipment : source) result.put(shipment.getId(), select(shipment,
                byShipment.getOrDefault(shipment.getId(), List.of()),
                lineReservations.getOrDefault(shipment.getId(), List.of()),
                priorAllocations.getOrDefault(shipment.getId(), List.of())));
        return result;
    }

    private Selection select(Shipment shipment, List<DhlInvoiceShipmentLine> source,
                             List<CustomerInvoiceDhlLine> reservations,
                             List<CustomerInvoiceShipment> priorAllocations) {
        Map<UUID, CustomerInvoiceDhlLine> reservedByLine = reservations.stream()
                .collect(Collectors.toMap(value -> value.getLine().getId(), Function.identity()));
        Set<UUID> invoicesWithExactLines = reservations.stream().map(value -> value.getInvoice().getId()).collect(Collectors.toSet());
        Set<String> legacyCoveredInvoices = new HashSet<>();
        boolean shipmentMarkupApplied = false, ddMarkupApplied = false, historicalReview = false, activeInvoiceOperation = false;
        for (CustomerInvoiceShipment allocation : priorAllocations) {
            if ("CANCELLED".equals(allocation.getInvoice().getStatus())) continue;
            if (!"ISSUED".equals(allocation.getInvoice().getStatus())) activeInvoiceOperation = true;
            AllocationEvidence evidence = evidence(allocation);
            shipmentMarkupApplied |= evidence.shipmentMarkupApplied();
            ddMarkupApplied |= evidence.ddMarkupApplied();
            if (!invoicesWithExactLines.contains(allocation.getInvoice().getId())) {
                if ("ISSUED".equals(allocation.getInvoice().getStatus()) && allocation.getBillingSnapshot() != null) {
                    Set<String> covered = split(allocation.getBillingSnapshot().getInvoiceNumbers());
                    legacyCoveredInvoices.addAll(covered);
                    historicalReview |= covered.isEmpty();
                    shipmentMarkupApplied |= positive(allocation.getBillingSnapshot().getShipmentMarkup());
                    ddMarkupApplied |= positive(allocation.getBillingSnapshot().getDutyTaxPaidMarkup());
                } else if ("ISSUED".equals(allocation.getInvoice().getStatus())) {
                    historicalReview = true;
                } else if (!"ISSUED".equals(allocation.getInvoice().getStatus())) {
                    historicalReview = true;
                }
            }
        }

        List<String> errors = new ArrayList<>();
        if (shipment.getAccount().isCustomerBillingExcluded()) errors.add("A fiók számlázásból kizárt.");
        if ("PERCENTAGE".equalsIgnoreCase(shipment.getAccount().getPricingType()))
            errors.add("A százalékos ténylegesköltség-alap üzleti szabálya még nincs jóváhagyva.");
        if (historicalReview) errors.add("Korábbi, pontos DHL-sorallokáció nélküli aktív számlaművelet kézi felülvizsgálata szükséges.");
        if (activeInvoiceOperation) errors.add("A küldeményhez már tartozik folyamatban lévő, sikertelen vagy egyeztetendő számlaművelet.");

        List<DhlInvoiceShipmentLine> eligibleLines = new ArrayList<>();
        List<CustomerBillingBreakdownService.Item> items = new ArrayList<>();
        int billed = 0, reserved = 0;
        boolean eligibleFreight = false, eligibleDd = false;
        String currency = null;
        int positiveDdCharges = 0;
        for (DhlInvoiceShipmentLine line : source) {
            if (!"MATCHED".equals(line.getMatchingStatus())) continue;
            CustomerInvoiceDhlLine allocation = reservedByLine.get(line.getId());
            if (allocation != null) {
                if ("BILLED".equals(allocation.getStatus())) billed++; else reserved++;
                continue;
            }
            if (legacyCoveredInvoices.contains(line.getInvoiceImport().getInvoiceNumber())) { billed++; continue; }
            BigDecimal net = nvl(line.getAmountExclVat());
            if (net.signum() < 0 || nvl(line.getAmountInclVat()).signum() < 0) {
                errors.add("Negatív DHL korrekció vagy jóváírás érkezett: " + line.getInvoiceImport().getInvoiceNumber() + ".");
                continue;
            }
            if (net.signum() == 0) continue;
            if (currency == null) currency = line.getCurrency();
            else if (!currency.equals(line.getCurrency())) {
                errors.add("A számlázható DHL tételek több pénznemben érkeztek.");
                continue;
            }
            eligibleLines.add(line);
            switch (line.getLineClassification()) {
                case "FREIGHT" -> {
                    add(items, "FREIGHT", "Nemzetközi csomagszállítás", net);
                    eligibleFreight = true;
                }
                case "DUTIES_TAXES" -> {
                    DhlCustomsChargeClassifier.Result customs = DhlCustomsChargeClassifier.classify(line);
                    if (!customs.unknownCodes().isEmpty())
                        errors.add("Ismeretlen DHL vám/adó díjkód: " + String.join(", ", customs.unknownCodes()) + ".");
                    if (customs.knownTotal().compareTo(net) != 0)
                        errors.add("A DHL vám/adó díjak összege nem egyezik a számlasor nettó összegével.");
                    if (!customs.reconciles()) {
                        continue;
                    }
                    positiveDdCharges += line.getCharges().stream().filter(charge -> "DD".equalsIgnoreCase(charge.getCode()))
                            .map(IncrementalBillingService::chargeNetValue).filter(value -> value.signum() > 0).count();
                    add(items, "CUSTOMS_DUTY", "Import/export vám", customs.customsDuty());
                    add(items, "IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", customs.regulatoryFees());
                    add(items, "IMPORT_VAT", "Import ÁFA", customs.importVat());
                    add(items, "DD_HANDLING", "DDP ügyintézési díj", customs.ddHandling());
                    add(items, "CUSTOMS_PERSONALIZED_CLEARANCE", "Személyre szabott vámügyintézés", customs.personalizedClearance());
                    add(items, "CUSTOMS_WAREHOUSING", "Vámraktározás", customs.customsWarehousing());
                    eligibleDd |= customs.ddHandling().signum() > 0;
                }
                case "OTHER" -> add(items, "OTHER", "Egyéb szolgáltatás", net);
                default -> errors.add("Ismeretlen besorolású DHL számlatétel található.");
            }
        }
        if (positiveDdCharges > 1) errors.add("Több különálló pozitív DD díj található.");
        if (currency != null && !currency.equalsIgnoreCase(shipment.getCurrency()))
            errors.add("A DHL számla pénzneme nem egyezik a küldemény pénznemével.");
        if (eligibleDd && !"HUF".equals(currency)) errors.add("A DD felár csak HUF elszámolásnál alkalmazható.");
        boolean accountBillable = !shipment.getAccount().isCustomerBillingExcluded();
        boolean applyShipmentMarkup = accountBillable && eligibleFreight && !shipmentMarkupApplied
                && "FIXED".equalsIgnoreCase(shipment.getAccount().getPricingType());
        boolean applyDdMarkup = accountBillable && eligibleDd && !ddMarkupApplied;
        BigDecimal freightMarkup = applyShipmentMarkup ? nvl(shipment.getAccount().getPricingValue()) : ZERO;
        BigDecimal ddMarkup = applyDdMarkup ? ddMarkupHuf : ZERO;
        if (applyShipmentMarkup) add(items, "FREIGHT", "Szállítási szolgáltatás felára", freightMarkup);
        if (applyDdMarkup) add(items, "DD_HANDLING", "DDP ügyintézési felár", ddMarkup);
        items = aggregate(items);
        BigDecimal dhlNetCost = eligibleLines.stream().map(DhlInvoiceShipmentLine::getAmountExclVat)
                .map(IncrementalBillingService::nvl).reduce(ZERO, BigDecimal::add);
        BigDecimal total = items.stream().map(CustomerBillingBreakdownService.Item::amount).reduce(ZERO, BigDecimal::add);
        boolean hadBilled = billed > 0 || priorAllocations.stream().anyMatch(value -> "ISSUED".equals(value.getInvoice().getStatus()));
        String state;
        if (!errors.isEmpty()) state = "REVIEW_REQUIRED";
        else if (!eligibleLines.isEmpty()) state = hadBilled ? "NEW_UNBILLED_COSTS" : "UNBILLED";
        else if (reserved > 0) state = "PARTIALLY_BILLED";
        else if (hadBilled) state = "ALL_RECEIVED_BILLED";
        else state = "WAITING_FOR_DHL_COST";
        return new Selection(shipment, currency == null ? shipment.getCurrency() : currency, List.copyOf(eligibleLines),
                List.copyOf(items), breakdowns.parameters(shipment, source), money(dhlNetCost), money(freightMarkup),
                money(ddMarkup), money(total),
                applyShipmentMarkup, applyDdMarkup, state, List.copyOf(errors));
    }

    private AllocationEvidence evidence(CustomerInvoiceShipment allocation) {
        try {
            CustomerInvoiceService.CustomerAllocation value = json.readValue(allocation.getAllocationJson(), CustomerInvoiceService.CustomerAllocation.class);
            return new AllocationEvidence(value.shipmentMarkupApplied(), value.ddMarkupApplied());
        } catch (Exception ignored) {
            return new AllocationEvidence(false, false);
        }
    }

    private static BigDecimal chargeNetValue(DhlInvoiceCharge charge) {
        return nvl(charge.getCharge()).subtract(nvl(charge.getDiscount()));
    }
    private static void add(List<CustomerBillingBreakdownService.Item> items, String category, String description, BigDecimal amount) {
        if (amount != null && amount.signum() != 0) items.add(new CustomerBillingBreakdownService.Item(category, description, money(amount)));
    }
    private static List<CustomerBillingBreakdownService.Item> aggregate(List<CustomerBillingBreakdownService.Item> source) {
        Map<String, BigDecimal> amounts = new LinkedHashMap<>();
        Map<String, String> descriptions = new LinkedHashMap<>();
        source.forEach(item -> { amounts.merge(item.category(), item.amount(), BigDecimal::add); descriptions.putIfAbsent(item.category(), item.description()); });
        return amounts.entrySet().stream().map(entry -> new CustomerBillingBreakdownService.Item(
                entry.getKey(), descriptions.get(entry.getKey()), money(entry.getValue()))).toList();
    }
    private static Set<String> split(String source) {
        if (source == null || source.isBlank()) return Set.of();
        return new HashSet<>(Arrays.asList(source.split(",")));
    }
    private static boolean positive(BigDecimal value) { return value != null && value.signum() > 0; }
    private static BigDecimal nvl(BigDecimal value) { return value == null ? ZERO : value; }
    private static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }

    private record AllocationEvidence(boolean shipmentMarkupApplied, boolean ddMarkupApplied) {}
    public record Selection(Shipment shipment, String currency, List<DhlInvoiceShipmentLine> lines,
                            List<CustomerBillingBreakdownService.Item> items,
                            CustomerBillingBreakdownService.Parameters parameters, BigDecimal dhlNetCost,
                            BigDecimal freightMarkup, BigDecimal ddMarkup, BigDecimal netTotal,
                            boolean shipmentMarkupApplied, boolean ddMarkupApplied,
                            String state, List<String> errors) {
        public boolean billable() { return errors.isEmpty() && !lines.isEmpty() && netTotal.signum() > 0; }
    }
}
