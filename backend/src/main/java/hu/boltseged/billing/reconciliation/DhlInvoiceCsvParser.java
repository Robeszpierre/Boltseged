package hu.boltseged.billing.reconciliation;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

@Component
public class DhlInvoiceCsvParser {
    private static final List<DateTimeFormatter> DATES = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("dd.MM.yyyy"),
            DateTimeFormatter.BASIC_ISO_DATE
    );

    public ParsedInvoice parse(byte[] bytes) {
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try (var reader = new InputStreamReader(new ByteArrayInputStream(bytes), decoder);
             var csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true)
                     .setIgnoreEmptyLines(true).build().parse(reader)) {
            Map<String, String> headers = new LinkedHashMap<>();
            csv.getHeaderMap().keySet().forEach(header -> headers.put(normalize(header), header));
            requireHeader(headers, "Line Type", "linetype");
            requireHeader(headers, "Invoice Number", "invoicenumber");
            requireHeader(headers, "Currency", "currency", "invoicecurrency");
            requireHeader(headers, "Shipment Number", "shipmentnumber", "waybillnumber");
            requireHeader(headers, "Total amount (excl. VAT)", "totalamountexclvat", "totalexcludingvat", "totalamountexcludingvat");
            requireHeader(headers, "Total amount (incl. VAT)", "totalamountinclvat", "totalincludingvat", "totalamountincludingvat");
            requireHeader(headers, "Total Tax", "totaltax");

            Row invoiceRow = null;
            List<Row> shipmentRows = new ArrayList<>();
            for (CSVRecord record : csv) {
                if (record.size() > 2048) throw new IllegalArgumentException("A DHL CSV egyik sora túl sok oszlopot tartalmaz.");
                long rowCharacters = 0;
                for (String value : record) rowCharacters += value.length();
                if (rowCharacters > 2_000_000) throw new IllegalArgumentException("A DHL CSV egyik sora túl nagy.");
                Row row = new Row(record, headers);
                String type = row.text("linetype").toUpperCase(Locale.ROOT);
                if ("I".equals(type)) invoiceRow = row;
                else if ("S".equals(type)) shipmentRows.add(row);
            }
            if (invoiceRow == null) throw new IllegalArgumentException("A DHL CSV nem tartalmaz I típusú számlaösszesítő sort.");
            if (shipmentRows.isEmpty()) throw new IllegalArgumentException("A DHL CSV nem tartalmaz S típusú küldeménytételt.");

            String invoiceNumber = required(invoiceRow, "Invoice Number", "invoicenumber");
            String currency = required(invoiceRow, "Currency", "currency", "invoicecurrency").toUpperCase(Locale.ROOT);
            if (!currency.matches("[A-Z]{3}")) throw new IllegalArgumentException("Érvénytelen DHL számlapénznem: " + currency);
            String billingAccount = invoiceRow.first("billingaccount", "billingaccountnumber", "accountnumber", "account");
            String originalInvoice = invoiceRow.first("originalinvoicenumber", "originalinvoice");
            String identity = digest(String.join("|", normalizeValue(billingAccount), normalizeValue(invoiceNumber),
                    normalizeValue(originalInvoice), currency));

            List<ParsedLine> provisional = new ArrayList<>();
            for (Row row : shipmentRows) provisional.add(parseLine(row, currency));
            Map<String, Integer> occurrences = new HashMap<>();
            List<ParsedLine> lines = new ArrayList<>();
            for (ParsedLine line : provisional) {
                int ordinal = occurrences.merge(line.stableRowIdentity(), 1, Integer::sum);
                lines.add(line.withIdentity(digest(line.stableRowIdentity() + "#" + ordinal)));
            }
            List<String> identities = lines.stream().map(ParsedLine::stableRowIdentity).sorted().toList();
            String fingerprint = digest(String.join("|", invoiceNumber, currency,
                    String.valueOf(invoiceRow.first("invoicetype", "documenttype")),
                    String.valueOf(date(invoiceRow.first("invoicedate"))),
                    String.valueOf(date(invoiceRow.first("duedate", "paymentduedate"))),
                    decimal(invoiceRow, true, "totalamountexclvat", "totalexcludingvat", "totalamountexcludingvat"),
                    decimal(invoiceRow, true, "totalamountinclvat", "totalincludingvat", "totalamountincludingvat"),
                    decimal(invoiceRow, true, "totaltax"), String.join(",", identities)));

            return new ParsedInvoice(invoiceNumber, blankToNull(originalInvoice), identity, fingerprint,
                    blankToNull(invoiceRow.first("invoicetype", "documenttype")),
                    date(invoiceRow.first("invoicedate")), date(invoiceRow.first("duedate", "paymentduedate")),
                    currency, blankToNull(billingAccount),
                    money(invoiceRow.first("totalamountexclvat", "totalexcludingvat", "totalamountexcludingvat"), true, "Total amount (excl. VAT)"),
                    money(invoiceRow.first("totalamountinclvat", "totalincludingvat", "totalamountincludingvat"), true, "Total amount (incl. VAT)"),
                    money(invoiceRow.first("totaltax"), true, "Total Tax"), lines);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("A DHL CSV nem olvasható: " + ex.getMessage(), ex);
        }
    }

    private ParsedLine parseLine(Row row, String invoiceCurrency) {
        String shipmentNumber = required(row, "Shipment Number", "shipmentnumber", "waybillnumber");
        String currency = Optional.ofNullable(blankToNull(row.first("currency", "shipmentcurrency", "invoicecurrency")))
                .orElse(invoiceCurrency).toUpperCase(Locale.ROOT);
        BigDecimal excl = money(row.first("totalamountexclvat", "totalexcludingvat", "totalamountexcludingvat"), true, "Total amount (excl. VAT)");
        BigDecimal incl = money(row.first("totalamountinclvat", "totalincludingvat", "totalamountincludingvat"), true, "Total amount (incl. VAT)");
        BigDecimal tax = money(row.first("totaltax"), true, "Total Tax");
        List<ParsedCharge> charges = new ArrayList<>();
        for (int position = 1; position <= 9; position++) {
            String prefix = "xc" + position;
            String code = row.first(prefix + "code", prefix + "chargecode", "extracharge" + position + "code");
            String name = row.first(prefix + "name", prefix + "description", prefix + "chargedescription", "extracharge" + position + "name");
            BigDecimal charge = money(row.first(prefix + "charge", prefix + "amount", prefix + "chargeamount", "extracharge" + position + "amount"), false, prefix + " charge");
            String taxCode = row.first(prefix + "taxcode", "extracharge" + position + "taxcode");
            BigDecimal chargeTax = money(row.first(prefix + "tax", prefix + "taxamount", "extracharge" + position + "tax"), false, prefix + " tax");
            BigDecimal discount = money(row.first(prefix + "discount", prefix + "discountamount", "extracharge" + position + "discount"), false, prefix + " discount");
            BigDecimal total = money(row.first(prefix + "total", prefix + "totalamount", "extracharge" + position + "total"), false, prefix + " total");
            if (meaningfulChargeText(code) || meaningfulChargeText(name)
                    || anyNonZero(charge, chargeTax, discount, total))
                charges.add(new ParsedCharge(position, blankToNull(code), blankToNull(name), charge,
                        blankToNull(taxCode), chargeTax, discount, total));
        }
        String productCode = blankToNull(row.first("product", "productcode"));
        String productName = blankToNull(row.first("productname"));
        String classification = classify(productCode, productName);
        Map<String, String> raw = row.values();
        Integer pieces = integer(row.first("pieces", "numberofpieces"));
        BigDecimal weightCharge = money(row.first("weightcharge"), false, "Weight Charge");
        BigDecimal totalExtraCharges = money(row.first("totalextracharges", "totalextrachargesxc", "totaladditionalcharges"), false, "Total Extra Charges");
        String baseIdentity = digest(String.join("|", shipmentNumber, String.valueOf(date(row.first("shipmentdate"))),
                String.valueOf(productCode), String.valueOf(productName), currency, excl.toPlainString(),
                incl.toPlainString(), tax.toPlainString(), String.valueOf(pieces), String.valueOf(weightCharge),
                String.valueOf(totalExtraCharges), charges.toString()));
        return new ParsedLine(shipmentNumber, date(row.first("shipmentdate")), productCode, productName,
                pieces, currency, excl, incl, tax, weightCharge, totalExtraCharges,
                classification, baseIdentity, raw, charges);
    }

    static String classify(String productCode, String productName) {
        String code = productCode == null ? "" : productCode.trim().toUpperCase(Locale.ROOT);
        String name = productName == null ? "" : productName.trim().toUpperCase(Locale.ROOT);
        if ("Z".equals(code) || name.contains("DUTIES") && name.contains("TAX")) return "DUTIES_TAXES";
        if (Set.of("P", "U", "Y").contains(code) || name.contains("EXPRESS")) return "FREIGHT";
        return "OTHER";
    }

    private static void requireHeader(Map<String, String> headers, String display, String... names) {
        if (Arrays.stream(names).noneMatch(headers::containsKey))
            throw new IllegalArgumentException("Hiányzó kötelező DHL CSV oszlop: " + display);
    }
    private static String required(Row row, String display, String... keys) {
        String value = row.first(keys);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Hiányzó kötelező DHL CSV érték: " + display);
        return value.trim();
    }
    private static String decimal(Row row, boolean required, String... keys) {
        BigDecimal value = money(row.first(keys), required, keys[0]);
        return value == null ? "" : value.toPlainString();
    }
    static BigDecimal money(String source, boolean required, String field) {
        if (source == null || source.isBlank()) {
            if (required) throw new IllegalArgumentException("Hiányzó kötelező pénzösszeg: " + field);
            return null;
        }
        String value = source.trim().replace("\u00A0", "").replace(" ", "");
        int comma = value.lastIndexOf(',');
        int dot = value.lastIndexOf('.');
        if (comma >= 0 && dot >= 0) {
            char decimal = comma > dot ? ',' : '.';
            value = value.replace(decimal == ',' ? "." : ",", "");
            if (decimal == ',') value = value.replace(',', '.');
        } else if (comma >= 0) {
            if (value.matches("-?\\d{1,3}(,\\d{3})+")) value = value.replace(",", "");
            else value = value.replace(',', '.');
        }
        try { return new BigDecimal(value); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Érvénytelen pénzösszeg a(z) " + field + " mezőben: " + source); }
    }
    private static LocalDate date(String value) {
        if (value == null || value.isBlank()) return null;
        for (DateTimeFormatter format : DATES) try { return LocalDate.parse(value.trim(), format); }
        catch (DateTimeParseException ignored) {}
        throw new IllegalArgumentException("Érvénytelen dátum a DHL CSV-ben: " + value);
    }
    private static Integer integer(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Integer.valueOf(value.trim()); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Érvénytelen darabszám a DHL CSV-ben: " + value); }
    }
    static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
    static String fileDigest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
    private static String normalize(String value) { return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }
    private static String normalizeValue(String value) { return value == null ? "" : value.trim().toUpperCase(Locale.ROOT); }
    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static boolean meaningfulChargeText(String value) {
        if (value == null || value.isBlank()) return false;
        try { return new BigDecimal(value.trim()).compareTo(BigDecimal.ZERO) != 0; }
        catch (NumberFormatException ignored) { return true; }
    }
    private static boolean anyNonZero(BigDecimal... values) {
        return Arrays.stream(values).filter(Objects::nonNull).anyMatch(value -> value.compareTo(BigDecimal.ZERO) != 0);
    }

    private record Row(CSVRecord record, Map<String, String> headers) {
        String text(String key) { return Optional.ofNullable(first(key)).orElse("").trim(); }
        String first(String... keys) {
            for (String key : keys) {
                String original = headers.get(key);
                if (original != null && record.isMapped(original)) return record.get(original);
            }
            return null;
        }
        Map<String, String> values() {
            Map<String, String> result = new LinkedHashMap<>();
            headers.forEach((normalized, original) -> result.put(original, record.isMapped(original) ? record.get(original) : ""));
            return result;
        }
    }

    public record ParsedInvoice(String invoiceNumber, String originalInvoiceNumber, String invoiceIdentifier,
                                String contentFingerprint, String invoiceType, LocalDate invoiceDate,
                                LocalDate dueDate, String currency, String billingAccount,
                                BigDecimal headerTotalExclVat, BigDecimal headerTotalInclVat,
                                BigDecimal headerTax, List<ParsedLine> lines) {}
    public record ParsedLine(String shipmentNumber, LocalDate shipmentDate, String productCode, String productName,
                             Integer pieces, String currency, BigDecimal amountExclVat, BigDecimal amountInclVat,
                             BigDecimal totalTax, BigDecimal weightCharge, BigDecimal totalExtraCharges,
                             String classification, String stableRowIdentity, Map<String, String> rawRow,
                             List<ParsedCharge> charges) {
        ParsedLine withIdentity(String identity) { return new ParsedLine(shipmentNumber, shipmentDate, productCode,
                productName, pieces, currency, amountExclVat, amountInclVat, totalTax, weightCharge,
                totalExtraCharges, classification, identity, rawRow, charges); }
    }
    public record ParsedCharge(int position, String code, String name, BigDecimal charge, String taxCode,
                               BigDecimal tax, BigDecimal discount, BigDecimal total) {}
}
