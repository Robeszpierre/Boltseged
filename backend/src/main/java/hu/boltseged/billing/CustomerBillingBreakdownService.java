package hu.boltseged.billing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.*;
import java.util.*;

@Service
public class CustomerBillingBreakdownService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private final CustomerBillingBreakdownRepository breakdowns;
    private final DhlInvoiceShipmentLineRepository invoiceLines;
    private final ObjectMapper json;

    public CustomerBillingBreakdownService(CustomerBillingBreakdownRepository breakdowns,
                                           DhlInvoiceShipmentLineRepository invoiceLines, ObjectMapper json) {
        this.breakdowns = breakdowns; this.invoiceLines = invoiceLines; this.json = json;
    }

    @Transactional
    public CustomerBillingBreakdown ensure(ShipmentBillingSnapshot snapshot) {
        if (!snapshot.usesNetPricingBasis() && snapshot.getBilledAt() == null
                && !"INVOICED".equals(snapshot.getShipment().getBillingStatus()))
            throw new IllegalStateException("A korábbi bruttó költségalapú elszámolást újra le kell zárni.");
        return breakdowns.findByShipmentId(snapshot.getShipment().getId()).orElseGet(() -> create(snapshot));
    }

    @Transactional
    public void removeForRefinalization(ShipmentBillingSnapshot snapshot) {
        breakdowns.findByShipmentId(snapshot.getShipment().getId()).ifPresent(breakdowns::delete);
        breakdowns.flush();
    }

    private CustomerBillingBreakdown create(ShipmentBillingSnapshot snapshot) {
        if (!snapshot.usesNetPricingBasis())
            throw new IllegalStateException("A korábbi bruttó költségalapú elszámolást újra le kell zárni.");
        Shipment shipment = snapshot.getShipment();
        List<DhlInvoiceShipmentLine> lines = invoiceLines.findByShipmentId(shipment.getId());
        BigDecimal dd = money(snapshot.getDutyTaxPaidCost().add(snapshot.getDutyTaxPaidMarkup()));
        List<DhlCustomsChargeClassifier.Result> customs = lines.stream()
                .filter(line -> "DUTIES_TAXES".equals(line.getLineClassification()))
                .map(DhlCustomsChargeClassifier::classify).toList();
        if (customs.stream().anyMatch(value -> !value.reconciles()))
            throw new IllegalStateException("A DHL vám/adó díjkódjai nem sorolhatók be biztonságosan.");
        BigDecimal customsDuty = money(customs.stream().map(DhlCustomsChargeClassifier.Result::customsDuty)
                .reduce(ZERO, BigDecimal::add));
        BigDecimal regulatoryFees = money(customs.stream().map(DhlCustomsChargeClassifier.Result::regulatoryFees)
                .reduce(ZERO, BigDecimal::add));
        BigDecimal importVat = money(customs.stream().map(DhlCustomsChargeClassifier.Result::importVat)
                .reduce(ZERO, BigDecimal::add));
        BigDecimal importedDd = money(customs.stream().map(DhlCustomsChargeClassifier.Result::ddHandling)
                .reduce(ZERO, BigDecimal::add));
        BigDecimal personalizedClearance = money(customs.stream().map(DhlCustomsChargeClassifier.Result::personalizedClearance)
                .reduce(ZERO, BigDecimal::add));
        BigDecimal customsWarehousing = money(customs.stream().map(DhlCustomsChargeClassifier.Result::customsWarehousing)
                .reduce(ZERO, BigDecimal::add));
        if (importedDd.compareTo(money(snapshot.getDutyTaxPaidCost())) != 0)
            throw new IllegalStateException("A DHL DD díj nem egyezik a lezárt elszámolással.");
        BigDecimal freight = money(snapshot.getActualFreightCost().add(snapshot.getShipmentMarkup()));
        BigDecimal other = money(snapshot.getActualOtherCost());
        BigDecimal total = money(freight.add(customsDuty).add(regulatoryFees).add(importVat).add(dd)
                .add(personalizedClearance).add(customsWarehousing).add(other));
        if (total.compareTo(snapshot.getFinalCustomerPrice()) != 0)
            throw new IllegalStateException("Az ügyfél számlázási bontása nem egyezik a lezárt ügyfélárral.");

        List<Item> items = new ArrayList<>();
        add(items, "FREIGHT", "Nemzetközi csomagszállítás", freight);
        add(items, "CUSTOMS_DUTY", "Import/export vám", customsDuty);
        add(items, "IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", regulatoryFees);
        add(items, "IMPORT_VAT", "Import ÁFA", importVat);
        add(items, "DD_HANDLING", "DDP ügyintézési díj", dd);
        add(items, "CUSTOMS_PERSONALIZED_CLEARANCE", "Személyre szabott vámügyintézés", personalizedClearance);
        add(items, "CUSTOMS_WAREHOUSING", "Vámraktározás", customsWarehousing);
        add(items, "OTHER", "Egyéb szolgáltatás", other);
        Parameters parameters = parameters(shipment, lines);
        return breakdowns.save(new CustomerBillingBreakdown(snapshot, shipment, snapshot.getCurrency(), freight,
                customsDuty, importVat, dd, other.add(regulatoryFees).add(personalizedClearance).add(customsWarehousing),
                total, write(items), write(parameters)));
    }

    Parameters parameters(Shipment shipment, List<DhlInvoiceShipmentLine> lines) {
        JsonNode recipient = tree(shipment.getRecipient());
        JsonNode customs = tree(shipment.getCustoms());
        List<PackageParameter> packages = shipment.getPackages().stream().map(p -> new PackageParameter(
                p.getPackageIndex(), p.getWeight(), p.getLength(), p.getWidth(), p.getHeight(), "kg", "cm")).toList();
        List<String> surcharges = lines.stream().filter(line -> "FREIGHT".equals(line.getLineClassification()))
                .flatMap(line -> line.getCharges().stream())
                .filter(charge -> !"DD".equalsIgnoreCase(charge.getCode()))
                .map(charge -> charge.getName() == null || charge.getName().isBlank() ? charge.getCode() : charge.getName())
                .filter(Objects::nonNull).filter(value -> !value.isBlank()).distinct().sorted().toList();
        List<ImportedMeasurement> measurements = lines.stream()
                .filter(line -> "FREIGHT".equals(line.getLineClassification()))
                .map(this::measurement).filter(Objects::nonNull).toList();
        BigDecimal measuredWeight = uniqueWeight(measurements.stream()
                .filter(value -> "B".equals(value.flag())).map(ImportedMeasurement::weight).toList());
        BigDecimal volumetricWeight = uniqueWeight(measurements.stream()
                .filter(value -> "W".equals(value.flag())).map(ImportedMeasurement::weight).toList());
        BigDecimal chargeableWeight = uniqueWeight(measurements.stream().map(ImportedMeasurement::weight).toList());
        return new Parameters(shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                recipient.path("countryCode").asText(null), recipient.path("postalCode").asText(null), shipment.getDhlProductCode(),
                customs.path("incoterm").asText(null), packages.size(), packages,
                measuredWeight, volumetricWeight, chargeableWeight, surcharges);
    }

    Parameters parametersFromImportedData(Shipment shipment) {
        return parameters(shipment, invoiceLines.findByShipmentId(shipment.getId()));
    }

    List<DhlInvoiceShipmentLine> importedLines(UUID shipmentId, Collection<UUID> lineIds) {
        if (lineIds == null || lineIds.isEmpty()) return List.of();
        Set<UUID> selected = new HashSet<>(lineIds);
        return invoiceLines.findByShipmentId(shipmentId).stream()
                .filter(line -> selected.contains(line.getId())).toList();
    }

    private ImportedMeasurement measurement(DhlInvoiceShipmentLine line) {
        JsonNode raw = tree(line.getRawRow());
        String flag = rawValue(raw, "weightflag");
        BigDecimal weight = decimal(rawValue(raw, "weightkg"));
        if (flag == null || weight == null || weight.signum() <= 0) return null;
        flag = flag.trim().toUpperCase(Locale.ROOT);
        return Set.of("A", "B", "V", "W").contains(flag) ? new ImportedMeasurement(flag, weight) : null;
    }
    private static String rawValue(JsonNode raw, String normalizedName) {
        Iterator<Map.Entry<String, JsonNode>> fields = raw.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            if (field.getKey().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").equals(normalizedName))
                return field.getValue().asText(null);
        }
        return null;
    }
    private static BigDecimal decimal(String value) {
        if (value == null || value.isBlank()) return null;
        try { return new BigDecimal(value.trim().replace(',', '.')); }
        catch (NumberFormatException ignored) { return null; }
    }
    private static BigDecimal uniqueWeight(List<BigDecimal> values) {
        List<BigDecimal> distinct = values.stream().filter(Objects::nonNull).map(BigDecimal::stripTrailingZeros)
                .distinct().toList();
        return distinct.size() == 1 ? distinct.getFirst() : null;
    }

    private static void add(List<Item> items, String category, String description, BigDecimal amount) {
        if (amount.signum() != 0) items.add(new Item(category, description, amount));
    }
    private String write(Object value) { try { return json.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("A számlázási pillanatkép nem menthető.", e); } }
    private JsonNode tree(String value) { try { return value == null ? json.createObjectNode() : json.readTree(value); }
        catch (JsonProcessingException e) { return json.createObjectNode(); } }
    private static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }

    public record Item(String category, String description, BigDecimal amount) {}
    public record PackageParameter(int packageIndex, BigDecimal declaredWeight, BigDecimal length,
                                   BigDecimal width, BigDecimal height, String weightUnit, String dimensionUnit) {}
    public record Parameters(String trackingNumber, java.time.LocalDate shipmentDate, String destinationCountry,
                             String destinationPostalCode, String service, String incoterm, int packageCount, List<PackageParameter> packages,
                             BigDecimal measuredWeight, BigDecimal volumetricWeight, BigDecimal chargeableWeight,
                             List<String> surchargeDescriptions) {}
    private record ImportedMeasurement(String flag, BigDecimal weight) {}
}
