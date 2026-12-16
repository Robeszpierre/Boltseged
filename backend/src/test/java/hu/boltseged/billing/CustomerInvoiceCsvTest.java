package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerInvoiceCsvTest {
    @Test
    void exportsHungarianExcelCsvWithCompleteCustomerFreightTotals() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        Account account = new Account("Teszt Kft", "csv@example.com", "hash", "CUSTOMER");
        CustomerInvoice invoice = new CustomerInvoice(account, "HUF", "BS-test", "{}", "[]", "{}",
                new BigDecimal("30014"), BigDecimal.ZERO, new BigDecimal("30014"), new BigDecimal("30014"),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 9));
        invoice.issued(1, 2, "2026-000001", LocalDate.of(2026, 12, 1));

        CustomerBillingBreakdownService breakdowns = mock(CustomerBillingBreakdownService.class);
        Map<UUID, List<DhlInvoiceShipmentLine>> linesByShipment = new HashMap<>();
        add(invoice, account, json, breakdowns, linesByShipment, "7446931085", "7329", "2516", "4813");
        add(invoice, account, json, breakdowns, linesByShipment, "3638701920", "9159", "3113", "6046");
        add(invoice, account, json, breakdowns, linesByShipment, "8528284391", "9353", "3307", "6046");

        CustomerInvoiceRepository invoices = mock(CustomerInvoiceRepository.class);
        when(invoices.findDetailedById(invoice.getId())).thenReturn(Optional.of(invoice));
        when(breakdowns.importedLines(any(UUID.class), anyCollection())).thenAnswer(invocation ->
                linesByShipment.getOrDefault(invocation.getArgument(0), List.of()));
        CustomerBillingPortalService service = new CustomerBillingPortalService(mock(ShipmentRepository.class),
                mock(ShipmentBillingSnapshotRepository.class), breakdowns, invoices,
                mock(CustomerInvoiceShipmentRepository.class), mock(BillingReconciliationService.class),
                mock(IncrementalBillingService.class), mock(BillingoSettingsRepository.class),
                mock(CustomerInvoiceCalculator.class), json);

        byte[] bytes = service.invoiceCsv(account, invoice.getId());
        String csv = new String(bytes, StandardCharsets.UTF_8);

        assertTrue(csv.startsWith("\uFEFFKövetési szám;Feladás dátuma;DHL szolgáltatás"));
        assertTrue(csv.contains("Import/export vám nettó;Egyéb import hatósági díjak nettó;Import ÁFA nettó"));
        assertEquals("7329", column(csv, "7446931085", "Fuvardíj összesen nettó"));
        assertEquals("9159", column(csv, "3638701920", "Fuvardíj összesen nettó"));
        assertEquals("9353", column(csv, "8528284391", "Fuvardíj összesen nettó"));
        assertEquals("4813", column(csv, "7446931085", "Alap fuvardíj nettó"));
        assertEquals("2516", column(csv, "7446931085", "Kiegészítő szolgáltatások nettó"));
        assertEquals("721", column(csv, "7446931085", "Import/export vám nettó"));
        assertEquals("452", column(csv, "7446931085", "Egyéb import hatósági díjak nettó"));
        assertEquals("0", column(csv, "7446931085", "Import ÁFA nettó"));
        assertEquals("3000", column(csv, "7446931085", "DD kezelés nettó"));
        assertEquals("DHL Express Worldwide", unquote(column(csv, "7446931085", "DHL szolgáltatás")));
        assertTrue(csv.contains("Üzemanyag-felár"));
        assertTrue(csv.contains("2026-000001"));
        assertFalse(csv.contains("2026-000002"));
        assertTrue(csv.contains("1,5"));
        assertFalse(csv.contains("dhlEstimatedCost"));
        assertFalse(csv.contains("markup"));
        assertFalse(csv.contains("margin"));
    }

    private static void add(CustomerInvoice invoice, Account account, ObjectMapper json,
                            CustomerBillingBreakdownService breakdowns,
                            Map<UUID, List<DhlInvoiceShipmentLine>> linesByShipment,
                            String tracking, String totalFreight, String supplement, String base) throws Exception {
        Shipment shipment = new Shipment(account, "key-" + tracking, "P", LocalDate.of(2026, 11, 1),
                "{\"countryCode\":\"HU\"}", "{\"countryCode\":\"US\"}",
                List.of(new Shipment.PackageInput(new BigDecimal("1.5"), new BigDecimal("20"),
                        new BigDecimal("10"), new BigDecimal("5"))));
        shipment.complete(tracking, "dhl-" + tracking, List.of("piece"), new BigDecimal("1"), "HUF");
        DhlInvoiceShipmentLine line = new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, tracking,
                shipment.getShipDate(), "P", "EXPRESS WORLDWIDE", 1, "HUF", new BigDecimal(totalFreight),
                new BigDecimal(totalFreight), BigDecimal.ZERO, new BigDecimal(base), new BigDecimal(supplement),
                "FREIGHT", "MATCHED", UUID.randomUUID().toString(), "{}");
        line.addCharge(new DhlInvoiceCharge(line, 1, "FF", "FUEL SURCHARGE", new BigDecimal(supplement),
                null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal(supplement)));
        linesByShipment.put(shipment.getId(), List.of(line));
        List<CustomerInvoiceCalculator.InvoiceItem> items = new ArrayList<>();
        items.add(new CustomerInvoiceCalculator.InvoiceItem("FREIGHT",
                "Csomagküldés szervezés EU-n kívülre", new BigDecimal(totalFreight), "net", "EUK",
                BigDecimal.ZERO, new BigDecimal(totalFreight), BigDecimal.ZERO, new BigDecimal(totalFreight), List.of(tracking)));
        BigDecimal allocationTotal = new BigDecimal(totalFreight);
        if ("7446931085".equals(tracking)) {
            items.add(invoiceItem("CUSTOMS_DUTY", "Import/export vám", "721", tracking));
            items.add(invoiceItem("IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", "452", tracking));
            items.add(invoiceItem("DD_HANDLING", "DDP ügyintézési díj", "3000", tracking));
            allocationTotal = allocationTotal.add(new BigDecimal("4173"));
        }
        CustomerInvoiceService.CustomerAllocation allocation = new CustomerInvoiceService.CustomerAllocation(
                items, allocationTotal, BigDecimal.ZERO, allocationTotal,
                List.of(line.getId()), true, false);
        invoice.addShipment(new CustomerInvoiceShipment(invoice, shipment, json.writeValueAsString(allocation)));
        when(breakdowns.parametersFromImportedData(shipment)).thenReturn(new CustomerBillingBreakdownService.Parameters(
                tracking, shipment.getShipDate(), "US", "94703", "P", "DAP", 1,
                List.of(new CustomerBillingBreakdownService.PackageParameter(1, new BigDecimal("1.5"),
                        new BigDecimal("20"), new BigDecimal("10"), new BigDecimal("5"), "kg", "cm")),
                new BigDecimal("1.7"), null, new BigDecimal("1.7"), List.of("FUEL SURCHARGE")));
    }

    private static CustomerInvoiceCalculator.InvoiceItem invoiceItem(String category, String description,
                                                                      String amount, String tracking) {
        BigDecimal value = new BigDecimal(amount);
        return new CustomerInvoiceCalculator.InvoiceItem(category, description, value, "net", "TAM",
                BigDecimal.ZERO, value, BigDecimal.ZERO, value, List.of(tracking));
    }

    private static String column(String csv, String tracking, String header) {
        String[] lines = csv.replace("\uFEFF", "").split("\\R");
        String[] headers = lines[0].split(";", -1);
        int index = Arrays.asList(headers).indexOf(header);
        String row = Arrays.stream(lines).filter(value -> value.startsWith("\"" + tracking + "\""))
                .findFirst().orElseThrow();
        return row.split(";", -1)[index];
    }
    private static String unquote(String value) { return value.replaceAll("^\"|\"$", ""); }
}
