package hu.boltseged.billing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.math.*;
import java.util.*;

@Component
public class CustomerInvoiceCalculator {
    public static final String EXPORT_EXEMPTION_COMMENT = "MENTES ÁFA TV. § 102 93-EXEMPT VAT ACT § 102 93";
    public static final String PORTAL_DETAILS_COMMENT = "A számlához tartozó küldemények tételes részletezése a boltseged.hu ügyfélportál Számlázás menüpontjában érhető el.";
    private static final Set<String> BILLINGO_VAT_CODES = Set.of("0%", "1%", "2%", "3%", "4%", "5%", "6%", "7%", "8%", "9%",
            "10%", "11%", "12%", "13%", "14%", "15%", "16%", "17%", "18%", "19%", "20%", "21%", "22%", "23%", "24%", "25%", "26%", "27%",
            "AAM", "AM", "EU", "EUK", "F.AFA", "FAD", "K.AFA", "MAA", "TAM", "ÁKK", "ÁTHK");
    private final ObjectMapper json;
    public CustomerInvoiceCalculator(ObjectMapper json) { this.json = json; }

    public Result calculate(List<CustomerBillingBreakdown> breakdowns, BillingoSettings settings) {
        return calculateSources(breakdowns.stream().map(breakdown -> new Source(
                readItems(breakdown.getItemsJson()), readParameters(breakdown.getParametersJson()),
                breakdown.getShipment().getMasterTrackingNumber(), breakdown.getTotalAmount())).toList(), settings);
    }

    public Result calculateSources(List<Source> sources, BillingoSettings settings) {
        List<String> errors = new ArrayList<>();
        Map<String, Category> categories = new LinkedHashMap<>();
        BigDecimal agreed = zero();
        for (Source source : sources) {
            for (var item : source.items()) {
                agreed = agreed.add(item.amount());
                BillingoSettings.Tax tax = tax(item.category(), settings, source.parameters(), errors);
                if (tax == null) continue;
                String key = item.category() + "|" + tax.code() + "|" + tax.percent();
                categories.computeIfAbsent(key, ignored -> new Category(item.category(),
                                invoiceDescription(item, source.parameters()), tax))
                        .add(item.amount(), source.trackingNumber());
            }
        }
        List<InvoiceItem> invoiceItems = new ArrayList<>();
        BigDecimal net = zero(), vat = zero(), gross = zero();
        boolean exportExempt = false;
        for (Category category : categories.values()) {
            if (category.amount.signum() == 0) continue;
            BigDecimal itemNet = money(category.amount);
            BigDecimal itemVat = money(itemNet.multiply(category.tax.percent()).movePointLeft(2));
            BigDecimal itemGross = money(itemNet.add(itemVat));
            net = net.add(itemNet); vat = vat.add(itemVat); gross = gross.add(itemGross);
            exportExempt |= "EUK".equals(category.tax.code());
            invoiceItems.add(new InvoiceItem(category.key, category.description, category.amount, "net",
                    category.tax.code(), category.tax.percent(), itemNet, itemVat, itemGross,
                    List.copyOf(category.trackingNumbers)));
        }
        BigDecimal breakdownTotal = sources.stream().map(Source::totalAmount).reduce(zero(), BigDecimal::add);
        if (money(agreed).compareTo(money(breakdownTotal)) != 0) errors.add("A számlatételek összege nem egyezik a lezárt ügyfélárral.");
        if (errors.isEmpty() && money(net).compareTo(money(agreed)) != 0)
            errors.add("A nettó számlaösszeg kerekítés után nem egyezik a lezárt ügyfélárral.");
        String invoiceComment = exportExempt
                ? EXPORT_EXEMPTION_COMMENT + "\n" + PORTAL_DETAILS_COMMENT
                : PORTAL_DETAILS_COMMENT;
        return new Result(List.copyOf(invoiceItems), money(agreed), money(net), money(vat), money(gross),
                invoiceComment, List.copyOf(errors));
    }

    private BillingoSettings.Tax tax(String key, BillingoSettings settings,
                                     CustomerBillingBreakdownService.Parameters parameters, List<String> errors) {
        if ("CUSTOMS_DUTY".equals(key) || "IMPORT_REGULATORY_FEES".equals(key) || "IMPORT_VAT".equals(key))
            return new BillingoSettings.Tax("TAM", BigDecimal.ZERO);
        if ("FREIGHT".equals(key) || "DD_HANDLING".equals(key)
                || "CUSTOMS_PERSONALIZED_CLEARANCE".equals(key) || "CUSTOMS_WAREHOUSING".equals(key))
            return destinationTax(key, parameters, errors);

        BillingoSettings.Tax configured = settings.otherTax();
        boolean hasCode = configured.code() != null && !configured.code().isBlank();
        boolean hasPercent = configured.percent() != null;
        if (hasCode != hasPercent) {
            errors.add(key + " kategóriához hiányos az ÁFA-felülírás.");
            return null;
        }
        if (hasCode) return validateTax(key, configured, errors);
        errors.add(key + " kategóriához nincs jóváhagyott ÁFA-kezelés.");
        return null;
    }
    private BillingoSettings.Tax destinationTax(String category,
                                                 CustomerBillingBreakdownService.Parameters parameters,
                                                 List<String> errors) {
        return switch (EuVatTerritory.resolve(parameters.destinationCountry(), parameters.destinationPostalCode())) {
            case EU -> new BillingoSettings.Tax("27%", new BigDecimal("27"));
            case NON_EU -> new BillingoSettings.Tax("EUK", BigDecimal.ZERO);
            case REVIEW_REQUIRED -> {
                errors.add("A célország vagy speciális ÁFA-terület miatt a " + category
                        + " adókezelését felül kell vizsgálni.");
                yield null;
            }
        };
    }
    private static String invoiceDescription(CustomerBillingBreakdownService.Item item,
                                             CustomerBillingBreakdownService.Parameters parameters) {
        if (!"FREIGHT".equals(item.category())) return item.description();
        return switch (EuVatTerritory.resolve(parameters.destinationCountry(), parameters.destinationPostalCode())) {
            case EU -> "Csomagküldés szervezés EU-n belülre";
            case NON_EU -> "Csomagküldés szervezés EU-n kívülre";
            case REVIEW_REQUIRED -> item.description();
        };
    }
    private BillingoSettings.Tax validateTax(String category, BillingoSettings.Tax tax, List<String> errors) {
        if (!BILLINGO_VAT_CODES.contains(tax.code())) {
            errors.add(category + " kategóriához érvénytelen Billingo ÁFA-kód tartozik.");
            return null;
        }
        if (tax.percent().signum() < 0) {
            errors.add(category + " kategóriához negatív ÁFA-százalék tartozik.");
            return null;
        }
        if (tax.code().endsWith("%")) {
            try {
                BigDecimal encoded = new BigDecimal(tax.code().substring(0, tax.code().length() - 1));
                if (encoded.compareTo(tax.percent()) != 0) {
                    errors.add(category + " kategóriánál az ÁFA-kód és az ÁFA-százalék nem egyezik.");
                    return null;
                }
            } catch (NumberFormatException exception) {
                errors.add(category + " kategóriához érvénytelen Billingo ÁFA-kód tartozik.");
                return null;
            }
        } else if (tax.percent().signum() != 0) {
            errors.add(category + " kategóriánál a speciális ÁFA-kódhoz csak 0% tartozhat.");
            return null;
        }
        return tax;
    }
    private List<CustomerBillingBreakdownService.Item> readItems(String value) { try {
        return json.readValue(value, new TypeReference<>() {});
    } catch (Exception e) { throw new IllegalStateException("A számlázási bontás nem olvasható.", e); } }
    private CustomerBillingBreakdownService.Parameters readParameters(String value) { try {
        return json.readValue(value, CustomerBillingBreakdownService.Parameters.class);
    } catch (Exception e) { throw new IllegalStateException("A számlázási paraméterek nem olvashatók.", e); } }
    private static BigDecimal zero() { return new BigDecimal("0.00"); }
    private static BigDecimal money(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP); }

    private static class Category {
        final String key; final String description; final BillingoSettings.Tax tax;
        BigDecimal amount = zero(); final Set<String> trackingNumbers = new LinkedHashSet<>();
        Category(String key, String description, BillingoSettings.Tax tax) { this.key = key; this.description = description; this.tax = tax; }
        void add(BigDecimal value, String tracking) { amount = amount.add(value); if (tracking != null) trackingNumbers.add(tracking); }
    }
    public record InvoiceItem(String category, String description, BigDecimal agreedAmount, String unitPriceType,
                              String vatCode, BigDecimal vatPercent, BigDecimal netAmount, BigDecimal vatAmount,
                              BigDecimal grossAmount, List<String> trackingNumbers) {}
    public record Result(List<InvoiceItem> items, BigDecimal agreedCustomerTotal, BigDecimal netTotal,
                         BigDecimal vatTotal, BigDecimal grossTotal, String invoiceComment, List<String> errors) {}
    public record Source(List<CustomerBillingBreakdownService.Item> items,
                         CustomerBillingBreakdownService.Parameters parameters,
                         String trackingNumber, BigDecimal totalAmount) {}
}
