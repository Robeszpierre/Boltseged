package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.Shipment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

class IssuedBillingTotalsServiceTest {
    @Test
    void reportsImmutableIssuedCostsRevenueAndMarkups() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        CustomerInvoiceShipmentRepository allocations = mock(CustomerInvoiceShipmentRepository.class);
        CustomerInvoiceDhlLineRepository lines = mock(CustomerInvoiceDhlLineRepository.class);
        Account account = new Account("Teszt Kft", "billing@example.com", "hash", "CUSTOMER");
        List<Shipment> shipments = new ArrayList<>();
        List<CustomerInvoiceShipment> issuedAllocations = new ArrayList<>();
        List<CustomerInvoiceDhlLine> billedLines = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            Shipment shipment = shipment(account, index);
            shipments.add(shipment);
            DhlInvoiceShipmentLine freight = line(shipment, "FREIGHT", "10000");
            List<DhlInvoiceShipmentLine> invoiceLines = new ArrayList<>(List.of(freight));
            List<CustomerInvoiceCalculator.InvoiceItem> items = new ArrayList<>();
            items.add(item("FREIGHT", "11000"));
            if (index < 2) {
                DhlInvoiceShipmentLine duties = line(shipment, "DUTIES_TAXES", "7426");
                duties.addCharge(new DhlInvoiceCharge(duties, 1, "DD", "DUTY TAX PAID", new BigDecimal("2000"),
                        null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("2000")));
                invoiceLines.add(duties);
                items.add(item("IMPORT_VAT", "5426"));
                items.add(item("DD_HANDLING", "3000"));
            }
            BigDecimal customerNet = items.stream().map(CustomerInvoiceCalculator.InvoiceItem::netAmount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            CustomerInvoice invoice = new CustomerInvoice(account, "HUF", "BS-" + index, "{}", "[]", "{}",
                    customerNet, BigDecimal.ZERO, customerNet, customerNet, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 9));
            CustomerInvoiceService.CustomerAllocation frozen = new CustomerInvoiceService.CustomerAllocation(items,
                    customerNet, BigDecimal.ZERO, customerNet, invoiceLines.stream().map(DhlInvoiceShipmentLine::getId).toList(),
                    true, index < 2);
            CustomerInvoiceShipment allocation = new CustomerInvoiceShipment(invoice, shipment, json.writeValueAsString(frozen));
            invoice.addShipment(allocation);
            invoice.issued(1, index + 1L, "2026-" + (index + 1), LocalDate.of(2026, 12, 1));
            issuedAllocations.add(allocation);
            for (DhlInvoiceShipmentLine line : invoiceLines) {
                CustomerInvoiceDhlLine reserved = new CustomerInvoiceDhlLine(invoice, line, shipment);
                reserved.billed();
                billedLines.add(reserved);
            }
        }
        when(allocations.findByShipmentIdIn(anyCollection())).thenReturn(issuedAllocations);
        when(lines.findByShipmentIdIn(anyCollection())).thenReturn(billedLines);

        Map<UUID, IssuedBillingTotalsService.Totals> result =
                new IssuedBillingTotalsService(allocations, lines, json).totals(shipments);

        BigDecimal dhl = result.values().stream().map(IssuedBillingTotalsService.Totals::dhlNetCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal customer = result.values().stream().map(IssuedBillingTotalsService.Totals::customerNet).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal freightMarkup = result.values().stream().map(IssuedBillingTotalsService.Totals::freightMarkup).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal ddMarkup = result.values().stream().map(IssuedBillingTotalsService.Totals::ddMarkup).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal margin = result.values().stream().map(IssuedBillingTotalsService.Totals::netMargin).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(new BigDecimal("54852"), dhl);
        assertEquals(new BigDecimal("60852"), customer);
        assertEquals(new BigDecimal("4000"), freightMarkup);
        assertEquals(new BigDecimal("2000"), ddMarkup);
        assertEquals(new BigDecimal("6000"), margin);
    }

    private static Shipment shipment(Account account, int index) {
        Shipment shipment = new Shipment(account, "key-" + index, "P", LocalDate.of(2026, 12, 1), "{}", "{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("TRACK-" + index, "dhl-" + index, List.of("piece"), BigDecimal.ONE, "HUF");
        return shipment;
    }
    private static DhlInvoiceShipmentLine line(Shipment shipment, String classification, String amount) {
        BigDecimal value = new BigDecimal(amount);
        return new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, shipment.getMasterTrackingNumber(),
                shipment.getShipDate(), "P", "EXPRESS WORLDWIDE", 1, "HUF", value, value,
                BigDecimal.ZERO, "FREIGHT".equals(classification) ? value : BigDecimal.ZERO, BigDecimal.ZERO,
                classification, "MATCHED", UUID.randomUUID().toString(), "{}");
    }
    private static CustomerInvoiceCalculator.InvoiceItem item(String category, String amount) {
        BigDecimal value = new BigDecimal(amount);
        return new CustomerInvoiceCalculator.InvoiceItem(category, category, value, "net", "EUK", BigDecimal.ZERO,
                value, BigDecimal.ZERO, value, List.of("tracking"));
    }
}
