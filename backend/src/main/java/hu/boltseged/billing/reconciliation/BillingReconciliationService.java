package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.account.AccountRepository;
import hu.boltseged.billing.CustomerInvoiceShipmentRepository;
import hu.boltseged.billing.CustomerBillingBreakdownService;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Service
public class BillingReconciliationService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final ShipmentRepository shipments;
    private final AccountRepository accounts;
    private final DhlInvoiceShipmentLineRepository lines;
    private final ShipmentBillingSnapshotRepository snapshots;
    private final ObjectMapper json;
    private final BigDecimal ddMarkupHuf;
    private final CustomerInvoiceShipmentRepository invoiceReservations;
    private final CustomerBillingBreakdownService customerBreakdowns;

    @Autowired
    public BillingReconciliationService(ShipmentRepository shipments, AccountRepository accounts,
                                        DhlInvoiceShipmentLineRepository lines,
                                        ShipmentBillingSnapshotRepository snapshots, ObjectMapper json,
                                        @Value("${app.billing.dd-markup-huf:1000}") BigDecimal ddMarkupHuf,
                                        CustomerInvoiceShipmentRepository invoiceReservations,
                                        CustomerBillingBreakdownService customerBreakdowns) {
        this.shipments = shipments; this.accounts = accounts; this.lines = lines; this.snapshots = snapshots; this.json = json;
        this.ddMarkupHuf = ddMarkupHuf.setScale(2, RoundingMode.HALF_UP);
        this.invoiceReservations = invoiceReservations;
        this.customerBreakdowns = customerBreakdowns;
    }

    BillingReconciliationService(ShipmentRepository shipments, AccountRepository accounts,
                                 DhlInvoiceShipmentLineRepository lines,
                                 ShipmentBillingSnapshotRepository snapshots, ObjectMapper json,
                                 BigDecimal ddMarkupHuf) {
        this.shipments = shipments; this.accounts = accounts; this.lines = lines; this.snapshots = snapshots; this.json = json;
        this.ddMarkupHuf = ddMarkupHuf.setScale(2, RoundingMode.HALF_UP); this.invoiceReservations = null; this.customerBreakdowns = null;
    }

    @Transactional(readOnly = true)
    public Calculation calculate(Shipment shipment) {
        return calculate(shipment, lines.findByShipmentId(shipment.getId()), snapshots.findByShipmentId(shipment.getId()).orElse(null));
    }

    @Transactional(readOnly = true)
    public Map<UUID, Calculation> calculateAll(Collection<Shipment> source) {
        if (source.isEmpty()) return Map.of();
        List<UUID> ids = source.stream().map(Shipment::getId).toList();
        Map<UUID, List<DhlInvoiceShipmentLine>> linesByShipment = new HashMap<>();
        lines.findByShipmentIdIn(ids).forEach(line -> linesByShipment.computeIfAbsent(line.getShipment().getId(), ignored -> new ArrayList<>()).add(line));
        Map<UUID, ShipmentBillingSnapshot> snapshotsByShipment = new HashMap<>();
        snapshots.findByShipmentIdIn(ids).forEach(snapshot -> snapshotsByShipment.put(snapshot.getShipment().getId(), snapshot));
        Map<UUID, Calculation> result = new LinkedHashMap<>();
        source.forEach(shipment -> result.put(shipment.getId(), calculate(shipment,
                linesByShipment.getOrDefault(shipment.getId(), List.of()), snapshotsByShipment.get(shipment.getId()))));
        return result;
    }

    Calculation calculate(Shipment shipment, List<DhlInvoiceShipmentLine> invoiceLines, ShipmentBillingSnapshot snapshot) {
        if (invoiceLines.isEmpty()) return empty(shipment, snapshot);
        Set<String> currencies = new TreeSet<>();
        invoiceLines.forEach(line -> currencies.add(line.getCurrency()));
        boolean multipleCurrencies = currencies.size() != 1;
        String currency = multipleCurrencies ? null : currencies.iterator().next();
        Map<String, BigDecimal> totalsByCurrency = new TreeMap<>();
        invoiceLines.forEach(line -> totalsByCurrency.merge(line.getCurrency(), line.getAmountExclVat(), BigDecimal::add));
        BigDecimal rawFreight = sum(invoiceLines, "FREIGHT", DhlInvoiceShipmentLine::getAmountExclVat);
        BigDecimal rawDuties = sum(invoiceLines, "DUTIES_TAXES", DhlInvoiceShipmentLine::getAmountExclVat);
        BigDecimal rawOther = sum(invoiceLines, "OTHER", DhlInvoiceShipmentLine::getAmountExclVat);
        BigDecimal rawNet = invoiceLines.stream().map(DhlInvoiceShipmentLine::getAmountExclVat).reduce(ZERO, BigDecimal::add);
        BigDecimal rawTax = invoiceLines.stream().map(DhlInvoiceShipmentLine::getTotalTax).reduce(ZERO, BigDecimal::add);
        BigDecimal rawActual = invoiceLines.stream().map(DhlInvoiceShipmentLine::getAmountInclVat).reduce(ZERO, BigDecimal::add);
        BigDecimal freight = multipleCurrencies ? null : rawFreight;
        BigDecimal duties = multipleCurrencies ? null : rawDuties;
        BigDecimal other = multipleCurrencies ? null : rawOther;
        BigDecimal net = multipleCurrencies ? null : rawNet;
        BigDecimal tax = multipleCurrencies ? null : rawTax;
        BigDecimal actual = multipleCurrencies ? null : rawActual;
        List<DhlInvoiceCharge> ddCharges = invoiceLines.stream().flatMap(line -> line.getCharges().stream())
                .filter(charge -> "DD".equalsIgnoreCase(charge.getCode())).toList();
        BigDecimal rawDdCost = ddCharges.stream().map(BillingReconciliationService::chargeNetValue).reduce(ZERO, BigDecimal::add);
        BigDecimal ddCost = multipleCurrencies ? null : rawDdCost;
        long positiveDd = ddCharges.stream().map(BillingReconciliationService::chargeNetValue)
                .filter(value -> value.signum() > 0).count();
        boolean hasOther = invoiceLines.stream().anyMatch(line -> "OTHER".equals(line.getLineClassification()));
        boolean hasMatchReview = invoiceLines.stream().anyMatch(line -> !"MATCHED".equals(line.getMatchingStatus()));
        boolean percentage = "PERCENTAGE".equalsIgnoreCase(shipment.getAccount().getPricingType());
        boolean billingExcluded = shipment.getAccount().isCustomerBillingExcluded();
        boolean excludedUnbilled = billingExcluded && "UNBILLED".equals(shipment.getBillingStatus());
        boolean historicalBilledWithoutSnapshot = "INVOICED".equals(shipment.getBillingStatus()) && snapshot == null;
        Set<String> currentInvoices = invoiceLines.stream().map(line -> line.getInvoiceImport().getInvoiceNumber()).collect(java.util.stream.Collectors.toSet());
        Set<String> finalizedInvoices = snapshot == null || snapshot.getInvoiceNumbers().isBlank() ? Set.of()
                : new HashSet<>(Arrays.asList(snapshot.getInvoiceNumbers().split(",")));
        boolean lateAdjustment = snapshot != null && (actual == null || net == null || tax == null || currency == null
                || !currency.equals(snapshot.getCurrency()) || actual.compareTo(snapshot.getActualDhlTotal()) != 0
                || net.compareTo(snapshot.getDhlNetAmount()) != 0 || tax.compareTo(snapshot.getDhlTaxAmount()) != 0
                || !currentInvoices.equals(finalizedInvoices));
        boolean stalePricingBasis = snapshot != null && !snapshot.usesNetPricingBasis()
                && "UNBILLED".equals(shipment.getBillingStatus());

        String status;
        List<String> blockers = new ArrayList<>();
        if (multipleCurrencies) blockers.add("A DHL tételek több pénznemben érkeztek.");
        if (hasOther) blockers.add("Ismeretlen besorolású DHL számlatétel található.");
        if (hasMatchReview) blockers.add("Van felülvizsgálatra váró DHL tétel.");
        if (positiveDd > 1) blockers.add("Több különálló pozitív DD díj található.");
        if (!excludedUnbilled && rawDdCost.signum() > 0 && !"HUF".equals(currency)) blockers.add("A DD felár csak HUF elszámolásnál alkalmazható.");
        if (!excludedUnbilled && percentage) blockers.add("A százalékos ténylegesköltség-alap üzleti szabálya még nincs jóváhagyva.");
        if (historicalBilledWithoutSnapshot) blockers.add("A korábbi számlázáshoz nem tartozik ténylegesköltség-pillanatkép.");
        if (lateAdjustment) blockers.add("Utólagos DHL költség érkezett a lezárt elszámolás után.");
        if (stalePricingBasis) blockers.add("A lezárt elszámolás korábbi bruttó költségalapon készült; újra le kell zárni.");
        if (excludedUnbilled && snapshot != null) blockers.add("A lezárt elszámolás számlázási kizárás miatt felülvizsgálandó.");

        if (!blockers.isEmpty()) status = "REVIEW_REQUIRED";
        else if (rawFreight.signum() == 0 && rawDuties.signum() != 0) status = "DUTIES_ONLY";
        else if (rawFreight.signum() != 0 && rawDuties.signum() == 0 && customsDeclarable(shipment)) status = "FREIGHT_ONLY";
        else if (rawFreight.signum() != 0) status = "RECONCILED";
        else status = "REVIEW_REQUIRED";

        BigDecimal shipmentMarkup = ZERO;
        BigDecimal ddMarkup = ZERO;
        BigDecimal finalPrice = null;
        BigDecimal margin = null;
        if (!excludedUnbilled && "RECONCILED".equals(status) && "FIXED".equalsIgnoreCase(shipment.getAccount().getPricingType())) {
            shipmentMarkup = shipment.getAccount().getPricingValue().setScale(2, RoundingMode.HALF_UP);
            if (rawDdCost.signum() > 0) ddMarkup = ddMarkupHuf;
            finalPrice = net.add(shipmentMarkup).add(ddMarkup).setScale(2, RoundingMode.HALF_UP);
            margin = finalPrice.subtract(net).setScale(2, RoundingMode.HALF_UP);
        }
        List<String> invoiceNumbers = invoiceLines.stream().map(line -> line.getInvoiceImport().getInvoiceNumber()).distinct().sorted().toList();
        return new Calculation(shipment.getId(), currency, Map.copyOf(totalsByCurrency), freight, duties, other, actual, net, tax,
                shipment.getAccount().getPricingType(), shipment.getAccount().getPricingValue(), billingExcluded, shipmentMarkup,
                ddCost, ddMarkup, finalPrice, margin, status, snapshot != null, lateAdjustment,
                snapshot == null ? null : snapshot.getActualDhlTotal(),
                snapshot == null ? null : snapshot.getFinalCustomerPrice(),
                snapshot == null ? null : snapshot.getFinalizedAt(),
                snapshot == null ? null : snapshot.getBilledAt(), SnapshotView.from(snapshot),
                List.copyOf(blockers), invoiceNumbers);
    }

    @Transactional
    public ShipmentBillingSnapshot finalizeBilling(UUID shipmentId, Account admin) {
        Shipment shipment = shipments.findDetailedById(shipmentId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Account billingAccount = accounts.findByIdForBillingUpdate(shipment.getAccount().getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        rejectExcluded(billingAccount);
        var existing = snapshots.findByShipmentId(shipmentId);
        if (existing.isPresent()) {
            ShipmentBillingSnapshot snapshot = existing.get();
            if (snapshot.usesNetPricingBasis() || snapshot.getBilledAt() != null || "INVOICED".equals(shipment.getBillingStatus()))
                return snapshot;
            if (invoiceReservations != null && invoiceReservations.existsByShipmentId(shipmentId))
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "A korábbi elszámolás aktív Billingo számlaművelethez tartozik; előbb kézi ellenőrzés szükséges.");
            if (customerBreakdowns == null)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A nettó elszámolás újra-lezárása nem érhető el.");
            customerBreakdowns.removeForRefinalization(snapshot);
            snapshots.delete(snapshot);
            snapshots.flush();
        }
        Calculation calculation = calculate(shipment, lines.findByShipmentId(shipmentId), null);
        if (!"RECONCILED".equals(calculation.reconciliationStatus()) || calculation.finalCustomerPrice() == null)
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    calculation.blockers().isEmpty() ? "Az elszámolás még nem zárható le." : String.join(" ", calculation.blockers()));
        ShipmentBillingSnapshot saved = snapshots.save(new ShipmentBillingSnapshot(shipment, calculation, admin.getId()));
        if (customerBreakdowns != null) customerBreakdowns.ensure(saved);
        return saved;
    }

    @Transactional
    public void markInvoiced(List<UUID> shipmentIds, Account admin) {
        List<Shipment> selected = shipments.findAllById(shipmentIds);
        if (selected.size() != new HashSet<>(shipmentIds).size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        List<UUID> accountIds = selected.stream().map(shipment -> shipment.getAccount().getId()).distinct().sorted().toList();
        Map<UUID, Account> lockedAccounts = new HashMap<>();
        accounts.findAllByIdForBillingUpdate(accountIds).forEach(account -> lockedAccounts.put(account.getId(), account));
        if (lockedAccounts.size() != accountIds.size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (invoiceReservations != null) {
            selected = shipments.findAllForBillingByIdIn(shipmentIds);
            if (selected.size() != new HashSet<>(shipmentIds).size()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        Map<UUID, ShipmentBillingSnapshot> byShipment = new HashMap<>();
        snapshots.findByShipmentIdIn(shipmentIds).forEach(snapshot -> byShipment.put(snapshot.getShipment().getId(), snapshot));
        for (Shipment shipment : selected) {
            rejectExcluded(lockedAccounts.get(shipment.getAccount().getId()));
            if (invoiceReservations != null && invoiceReservations.existsByShipmentId(shipment.getId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A küldemény aktív Billingo számlaművelethez van foglalva.");
            if (!"CREATED".equals(shipment.getStatus()) || !"UNBILLED".equals(shipment.getBillingStatus()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Csak létrehozott, még nem számlázott küldemény jelölhető számlázottnak.");
            ShipmentBillingSnapshot snapshot = byShipment.get(shipment.getId());
            if (snapshot == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Előbb zárd le minden kijelölt küldemény DHL elszámolását.");
            if (!snapshot.usesNetPricingBasis())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "A korábbi bruttó költségalapú elszámolást újra le kell zárni számlázás előtt.");
            Calculation current = calculate(shipment, lines.findByShipmentId(shipment.getId()), snapshot);
            if (current.lateAdjustment()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Utólagos DHL költség miatt az elszámolás felülvizsgálata szükséges.");
            shipment.invoice(); snapshot.billed(admin.getId());
        }
        shipments.saveAll(selected);
    }

    @Transactional
    public RematchResult rematch() {
        int matched = 0, review = 0, unchanged = 0;
        for (DhlInvoiceShipmentLine line : lines.findRematchCandidates()) {
            List<Shipment> candidates = shipments.findAllByMasterTrackingNumber(line.getShipmentNumber().trim());
            if (candidates.size() == 1) { line.match(candidates.getFirst()); matched++; }
            else if (candidates.size() > 1) { line.reviewRequired(); review++; }
            else unchanged++;
        }
        return new RematchResult(matched, review, unchanged);
    }

    @Transactional(readOnly = true)
    public ShipmentDetail detail(UUID shipmentId) {
        Shipment shipment = shipments.findDetailedById(shipmentId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        List<DhlInvoiceShipmentLine> source = lines.findByShipmentId(shipmentId);
        Calculation calculation = calculate(shipment, source, snapshots.findByShipmentId(shipmentId).orElse(null));
        return new ShipmentDetail(calculation, source.stream().map(InvoiceLineView::from).toList());
    }

    private Calculation empty(Shipment shipment, ShipmentBillingSnapshot snapshot) {
        List<String> blockers = snapshot == null ? List.of("Még nem érkezett DHL számla.") : List.of("A lezárt elszámolás forrástételei nem találhatók.");
        boolean excludedUnbilled = shipment.getAccount().isCustomerBillingExcluded()
                && "UNBILLED".equals(shipment.getBillingStatus());
        return new Calculation(shipment.getId(), null, Map.of(), null, null, null, null, null, null,
                shipment.getAccount().getPricingType(), shipment.getAccount().getPricingValue(),
                shipment.getAccount().isCustomerBillingExcluded(), null, null,
                null, snapshot == null || excludedUnbilled ? null : snapshot.getFinalCustomerPrice(),
                snapshot == null || excludedUnbilled ? null : snapshot.getTotalMargin(),
                snapshot != null && excludedUnbilled ? "REVIEW_REQUIRED" : "NO_INVOICE", snapshot != null,
                false, snapshot == null ? null : snapshot.getActualDhlTotal(),
                snapshot == null ? null : snapshot.getFinalCustomerPrice(),
                snapshot == null ? null : snapshot.getFinalizedAt(), snapshot == null ? null : snapshot.getBilledAt(),
                SnapshotView.from(snapshot), blockers, List.of());
    }
    private boolean customsDeclarable(Shipment shipment) {
        try { return shipment.getCustoms() != null && json.readTree(shipment.getCustoms()).path("customsDeclarable").asBoolean(false); }
        catch (Exception ignored) { return true; }
    }
    private static BigDecimal sum(List<DhlInvoiceShipmentLine> lines, String classification,
                                  java.util.function.Function<DhlInvoiceShipmentLine, BigDecimal> mapper) {
        return lines.stream().filter(line -> classification.equals(line.getLineClassification())).map(mapper)
                .reduce(ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }
    private static BigDecimal chargeNetValue(DhlInvoiceCharge charge) {
        return Optional.ofNullable(charge.getCharge()).orElse(ZERO)
                .subtract(Optional.ofNullable(charge.getDiscount()).orElse(ZERO));
    }
    private static void rejectExcluded(Account account) {
        if (account.isCustomerBillingExcluded())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A saját céghez tartozó küldemény nem számlázható ki ügyfélnek.");
    }

    public record Calculation(UUID shipmentId, String currency, Map<String, BigDecimal> totalsByCurrency,
                              BigDecimal actualFreightCost,
                              BigDecimal actualDutiesTaxesCost, BigDecimal actualOtherCost,
                              BigDecimal actualDhlTotal, BigDecimal dhlNetAmount, BigDecimal dhlTaxAmount,
                              String pricingType, BigDecimal pricingValue, boolean customerBillingExcluded,
                              BigDecimal shipmentMarkup,
                              BigDecimal dutyTaxPaidCost, BigDecimal dutyTaxPaidMarkup,
                              BigDecimal finalCustomerPrice, BigDecimal totalMargin,
                              String reconciliationStatus, boolean finalized, boolean lateAdjustment,
                              BigDecimal finalizedActualDhlTotal, BigDecimal finalizedCustomerPrice,
                              Instant finalizedAt, Instant billedAt,
                              SnapshotView finalizedSnapshot,
                              List<String> blockers, List<String> invoiceNumbers) {}
    public record SnapshotView(String currency, BigDecimal actualFreightCost, BigDecimal actualDutiesTaxesCost,
                               BigDecimal actualOtherCost, BigDecimal actualDhlTotal, BigDecimal dhlNetAmount,
                               BigDecimal dhlTaxAmount, BigDecimal shipmentMarkup, BigDecimal dutyTaxPaidCost,
                               BigDecimal dutyTaxPaidMarkup, BigDecimal finalCustomerPrice, BigDecimal totalMargin,
                               String pricingBasis, Instant finalizedAt, Instant billedAt) {
        static SnapshotView from(ShipmentBillingSnapshot snapshot) {
            return snapshot == null ? null : new SnapshotView(snapshot.getCurrency(), snapshot.getActualFreightCost(),
                    snapshot.getActualDutiesTaxesCost(), snapshot.getActualOtherCost(), snapshot.getActualDhlTotal(),
                    snapshot.getDhlNetAmount(), snapshot.getDhlTaxAmount(), snapshot.getShipmentMarkup(),
                    snapshot.getDutyTaxPaidCost(), snapshot.getDutyTaxPaidMarkup(), snapshot.getFinalCustomerPrice(),
                    snapshot.getTotalMargin(), snapshot.getPricingBasis(), snapshot.getFinalizedAt(), snapshot.getBilledAt());
        }
    }
    public record RematchResult(int matched, int reviewRequired, int unchanged) {}
    public record ShipmentDetail(Calculation calculation, List<InvoiceLineView> invoiceLines) {}
    public record InvoiceLineView(UUID id, String invoiceNumber, LocalDate invoiceDate, String classification,
                                  String shipmentNumber, String productCode, String productName, String currency,
                                  BigDecimal amountExclVat, BigDecimal totalTax, BigDecimal amountInclVat,
                                  BigDecimal weightCharge, BigDecimal totalExtraCharges, List<ChargeView> charges) {
        static InvoiceLineView from(DhlInvoiceShipmentLine line) {
            return new InvoiceLineView(line.getId(), line.getInvoiceImport().getInvoiceNumber(),
                    line.getInvoiceImport().getInvoiceDate(), line.getLineClassification(), line.getShipmentNumber(),
                    line.getProductCode(), line.getProductName(), line.getCurrency(), line.getAmountExclVat(),
                    line.getTotalTax(), line.getAmountInclVat(), line.getWeightCharge(), line.getTotalExtraCharges(),
                    line.getCharges().stream().map(ChargeView::from).toList());
        }
    }
    public record ChargeView(int position, String code, String name, BigDecimal charge, String taxCode,
                             BigDecimal tax, BigDecimal discount, BigDecimal total) {
        static ChargeView from(DhlInvoiceCharge charge) { return new ChargeView(charge.getPosition(), charge.getCode(),
                charge.getName(), charge.getCharge(), charge.getTaxCode(), charge.getTax(), charge.getDiscount(), charge.getTotal()); }
    }
}
