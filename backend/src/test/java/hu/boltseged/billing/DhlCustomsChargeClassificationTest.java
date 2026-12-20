package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.Shipment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DhlCustomsChargeClassificationTest {
    @Test
    void separatesRealXxXkAndDdChargesForShipment2392939883() {
        Shipment shipment = shipment();
        DhlInvoiceShipmentLine line = duties(shipment, "3173");
        line.addCharge(charge(line, 1, "XX", "IMPORT/EXPORT VÁM", "721"));
        line.addCharge(charge(line, 2, "XK", "EGYÉB IMPORT HATÓSÁGI DÍJAK", "452"));
        line.addCharge(charge(line, 3, "DD", "DUTY TAX PAID", "2000"));

        IncrementalBillingService.Selection selection = selection(shipment, line);

        assertTrue(selection.errors().isEmpty());
        assertEquals(new BigDecimal("721.00"), amount(selection, "CUSTOMS_DUTY"));
        assertEquals(new BigDecimal("452.00"), amount(selection, "IMPORT_REGULATORY_FEES"));
        assertEquals(BigDecimal.ZERO.setScale(2), amount(selection, "IMPORT_VAT"));
        assertEquals(new BigDecimal("3000.00"), amount(selection, "DD_HANDLING"));
        assertEquals(new BigDecimal("4173.00"), selection.netTotal());
        assertEquals("Import/export vám", description(selection, "CUSTOMS_DUTY"));
        assertEquals("Egyéb import hatósági díjak", description(selection, "IMPORT_REGULATORY_FEES"));
    }

    @Test
    void mapsXbWjAndWkSeparatelyAndRejectsUnknownCustomsCodes() {
        Shipment shipment = shipment();
        DhlInvoiceShipmentLine known = duties(shipment, "20682");
        known.addCharge(charge(known, 1, "XB", "IMPORT/EXPORT ÁFA", "18682"));
        known.addCharge(charge(known, 2, "DD", "DUTY TAX PAID", "2000"));
        IncrementalBillingService.Selection mapped = selection(shipment, known);
        assertTrue(mapped.errors().isEmpty());
        assertEquals(new BigDecimal("18682.00"), amount(mapped, "IMPORT_VAT"));
        assertEquals(BigDecimal.ZERO.setScale(2), amount(mapped, "CUSTOMS_DUTY"));
        assertEquals(BigDecimal.ZERO.setScale(2), amount(mapped, "IMPORT_REGULATORY_FEES"));

        DhlInvoiceShipmentLine services = duties(shipment, "300");
        services.addCharge(charge(services, 1, "WJ", "CUSTOMIZED CLEARANCE", "100"));
        services.addCharge(charge(services, 2, "WK", "BONDED STORAGE", "200"));
        IncrementalBillingService.Selection serviceSelection = selection(shipment, services);
        assertTrue(serviceSelection.errors().isEmpty());
        assertEquals(new BigDecimal("100.00"), amount(serviceSelection, "CUSTOMS_PERSONALIZED_CLEARANCE"));
        assertEquals(new BigDecimal("200.00"), amount(serviceSelection, "CUSTOMS_WAREHOUSING"));

        DhlInvoiceShipmentLine unknown = duties(shipment, "100");
        unknown.addCharge(charge(unknown, 1, "ZZ", "ISMERETLEN", "100"));
        IncrementalBillingService.Selection blocked = selection(shipment, unknown);
        assertTrue(blocked.errors().stream().anyMatch(value -> value.contains("ZZ")));
        assertFalse(blocked.billable());
    }

    @Test
    void productionRegression3485863500KeepsWjSeparateAndAppliesOnlyFreightAndDdMarkups() {
        Shipment shipment = shipment();
        DhlInvoiceShipmentLine freight = line(shipment, "P", "EXPRESS WORLDWIDE", "23483", "FREIGHT");
        DhlInvoiceShipmentLine customs = duties(shipment, "24128");
        customs.addCharge(charge(customs, 1, "XX", "IMPORT/EXPORT VÁM", "3903"));
        customs.addCharge(charge(customs, 2, "XK", "EGYÉB IMPORT HATÓSÁGI DÍJAK", "445"));
        customs.addCharge(charge(customs, 3, "DD", "DUTY TAX PAID", "2000"));
        customs.addCharge(charge(customs, 4, "WJ", "CUSTOMIZED CLEARANCE", "17780"));

        IncrementalBillingService.Selection selection = selection(shipment, freight, customs);

        assertTrue(selection.errors().isEmpty());
        assertEquals(new BigDecimal("47611.00"), selection.dhlNetCost());
        assertEquals(new BigDecimal("1000.00"), selection.freightMarkup());
        assertEquals(new BigDecimal("1000.00"), selection.ddMarkup());
        assertEquals(new BigDecimal("49611.00"), selection.netTotal());
        assertEquals(new BigDecimal("17780.00"), amount(selection, "CUSTOMS_PERSONALIZED_CLEARANCE"));
    }

    @Test
    void faroeIslandsTracking4981279973AddsFixedMarkupToActualFreightOnce() {
        Shipment shipment = shipment("FO");
        DhlInvoiceShipmentLine freight = line(shipment, "P", "EXPRESS WORLDWIDE", "14504", "FREIGHT");

        IncrementalBillingService.Selection selected = selection(shipment, freight);

        assertTrue(selected.errors().isEmpty());
        assertEquals(new BigDecimal("14504.00"), selected.dhlNetCost());
        assertEquals(new BigDecimal("1000.00"), selected.freightMarkup());
        assertEquals(new BigDecimal("15504.00"), selected.netTotal());
    }

    private static IncrementalBillingService.Selection selection(Shipment shipment, DhlInvoiceShipmentLine... source) {
        DhlInvoiceShipmentLineRepository lines = mock(DhlInvoiceShipmentLineRepository.class);
        CustomerInvoiceDhlLineRepository lineAllocations = mock(CustomerInvoiceDhlLineRepository.class);
        CustomerInvoiceShipmentRepository shipmentAllocations = mock(CustomerInvoiceShipmentRepository.class);
        CustomerBillingBreakdownService breakdowns = mock(CustomerBillingBreakdownService.class);
        when(lines.findByShipmentIdIn(anyCollection())).thenReturn(List.of(source));
        when(lineAllocations.findByShipmentIdIn(anyCollection())).thenReturn(List.of());
        when(shipmentAllocations.findByShipmentIdIn(anyCollection())).thenReturn(List.of());
        when(breakdowns.parameters(eq(shipment), anyList())).thenReturn(new CustomerBillingBreakdownService.Parameters(
                shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                shipment.getRecipient().contains("FO") ? "FO" : "US", "32405", "P", "DDP", 1,
                List.of(), null, null, null, List.of()));
        return new IncrementalBillingService(lines, lineAllocations, shipmentAllocations, breakdowns,
                new ObjectMapper().findAndRegisterModules(), new BigDecimal("1000"))
                .selectAll(List.of(shipment)).get(shipment.getId());
    }

    private static Shipment shipment() {
        return shipment("US");
    }
    private static Shipment shipment(String destinationCountry) {
        Account account = new Account("Teszt Kft", UUID.randomUUID() + "@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, UUID.randomUUID().toString(), "P", LocalDate.of(2026, 10, 27),
                "{\"countryCode\":\"HU\"}", "{\"countryCode\":\"" + destinationCountry + "\"}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("2392939883", "dhl", List.of("piece"), BigDecimal.ONE, "HUF");
        return shipment;
    }
    private static DhlInvoiceShipmentLine duties(Shipment shipment, String net) {
        return line(shipment, "Z", "DUTIES & TAXES", net, "DUTIES_TAXES");
    }
    private static DhlInvoiceShipmentLine line(Shipment shipment, String productCode, String productName,
                                               String net, String classification) {
        BigDecimal value = new BigDecimal(net);
        return new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, shipment.getMasterTrackingNumber(),
                shipment.getShipDate(), productCode, productName, 1, "HUF", value, value, BigDecimal.ZERO,
                BigDecimal.ZERO, value, classification, "MATCHED", UUID.randomUUID().toString(), "{}");
    }
    private static DhlInvoiceCharge charge(DhlInvoiceShipmentLine line, int position, String code, String name, String amount) {
        BigDecimal value = new BigDecimal(amount);
        return new DhlInvoiceCharge(line, position, code, name, value, "Z", BigDecimal.ZERO, BigDecimal.ZERO, value);
    }
    private static BigDecimal amount(IncrementalBillingService.Selection selection, String category) {
        return selection.items().stream().filter(item -> category.equals(item.category()))
                .map(CustomerBillingBreakdownService.Item::amount).findFirst().orElse(BigDecimal.ZERO.setScale(2));
    }
    private static String description(IncrementalBillingService.Selection selection, String category) {
        return selection.items().stream().filter(item -> category.equals(item.category()))
                .map(CustomerBillingBreakdownService.Item::description).findFirst().orElseThrow();
    }
}
