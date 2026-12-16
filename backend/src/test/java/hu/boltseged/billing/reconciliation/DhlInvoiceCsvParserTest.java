package hu.boltseged.billing.reconciliation;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class DhlInvoiceCsvParserTest {
    private final DhlInvoiceCsvParser parser = new DhlInvoiceCsvParser();

    @Test
    void parsesInvoiceAndShipmentRowsAndFindsDdInAnyPosition() {
        var parsed = parser.parse(csv(false).getBytes(StandardCharsets.UTF_8));
        assertEquals("BUDIR00452196", parsed.invoiceNumber());
        assertEquals("HUF", parsed.currency());
        assertEquals(2, parsed.lines().size());
        assertEquals("FREIGHT", parsed.lines().getFirst().classification());
        assertEquals("DUTIES_TAXES", parsed.lines().get(1).classification());
        assertEquals(1, parsed.lines().get(1).charges().size());
        assertEquals("DD", parsed.lines().get(1).charges().getFirst().code());
        assertEquals(7, parsed.lines().get(1).charges().getFirst().position());
        assertEquals("2000", parsed.lines().get(1).charges().getFirst().total().toPlainString());
        assertEquals("20682", parsed.lines().get(1).totalExtraCharges().toPlainString());
    }

    @Test
    void contentFingerprintAndRowIdentitiesIgnoreRowOrderAndUtf8Bom() {
        var first = parser.parse(csv(false).getBytes(StandardCharsets.UTF_8));
        var second = parser.parse(("\uFEFF" + csv(true)).getBytes(StandardCharsets.UTF_8));
        assertEquals(first.invoiceIdentifier(), second.invoiceIdentifier());
        assertEquals(first.contentFingerprint(), second.contentFingerprint());
        assertEquals(first.lines().stream().map(DhlInvoiceCsvParser.ParsedLine::stableRowIdentity).sorted().toList(),
                second.lines().stream().map(DhlInvoiceCsvParser.ParsedLine::stableRowIdentity).sorted().toList());
    }

    @Test
    void malformedRequiredMoneyIsRejectedInsteadOfBecomingZero() {
        String invalid = csv(false).replaceFirst("\"20682\",\"20682\",\"0\"", "\"bad\",\"20682\",\"0\"");
        var error = assertThrows(IllegalArgumentException.class,
                () -> parser.parse(invalid.getBytes(StandardCharsets.UTF_8)));
        assertTrue(error.getMessage().contains("Érvénytelen pénzösszeg"));
    }

    @Test
    void preservesDhlWeightFieldsInRawRowWithoutTreatingWeightChargeAsWeight() {
        String header = row("Line Type", "Invoice Number", "Currency", "Shipment Number",
                "Total amount (excl. VAT)", "Total amount (incl. VAT)", "Total Tax",
                "Weight Flag", "Weight (kg)", "Weight Charge");
        String invoice = row("I", "INV-WEIGHT", "HUF", "", "100", "127", "27", "", "", "");
        String shipment = row("S", "INV-WEIGHT", "HUF", "1234567890", "100", "127", "27",
                "B", "1.50", "9999");

        var parsed = parser.parse((header + "\n" + invoice + "\n" + shipment + "\n")
                .getBytes(StandardCharsets.UTF_8));

        assertEquals("B", parsed.lines().getFirst().rawRow().get("Weight Flag"));
        assertEquals("1.50", parsed.lines().getFirst().rawRow().get("Weight (kg)"));
        assertEquals("9999", parsed.lines().getFirst().weightCharge().toPlainString());
    }

    private static String csv(boolean reverse) {
        String header = row("Line Type","Invoice Number","Invoice Identifier","Original Invoice Number","Invoice Type","Invoice Date","Due Date","Currency","Billing Account","Shipment Number","Shipment Date","Product","Product Name","Pieces","Total amount (excl. VAT)","Total amount (incl. VAT)","Total Tax","Weight Charge","Total Extra Charges (XC)","XC1 Code","XC1 Name","XC1 Charge","XC1 Tax Code","XC1 Tax","XC1 Discount","XC1 Total","XC7 Code","XC7 Name","XC7 Charge","XC7 Tax Code","XC7 Tax","XC7 Discount","XC7 Total");
        String invoice = row("I","BUDIR00452196","IR00452196","","INVOICE","20261101","20261130","HUF","123456789","","","","","","29035","29035","0","","","0","0","0.00","0","0.00","0.00","0.00","","","","","","","");
        String freight = row("S","BUDIR00452196","IR00452196","","INVOICE","20261101","20261130","HUF","123456789","8528284391","20261028","P","EXPRESS WORLDWIDE nondoc","1","8353","8353","0","6000","2353","0","0","0.00","0","0.00","0.00","0.00","","","","","","","");
        String duties = row("S","BUDIR00452196","IR00452196","","INVOICE","20261101","20261130","HUF","123456789","8528284391","20261028","Z","DUTIES & TAXES","1","20682","20682","0","0","20682","0","0","0.00","0","0.00","0.00","0.00","DD","DUTY TAX PAID","2000","","0","0","2000");
        return header + "\n" + invoice + "\n" + (reverse ? duties + "\n" + freight : freight + "\n" + duties) + "\n";
    }
    private static String row(String... values) {
        return java.util.Arrays.stream(values).map(value -> "\"" + value.replace("\"", "\"\"") + "\"")
                .collect(java.util.stream.Collectors.joining(","));
    }
}
