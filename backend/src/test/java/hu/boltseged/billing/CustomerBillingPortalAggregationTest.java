package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.BillingReconciliationService;
import hu.boltseged.billing.reconciliation.ShipmentBillingSnapshotRepository;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomerBillingPortalAggregationTest {
    @Test
    void aggregatesAllIssuedInvoicesAndKeepsPendingSeparate() throws Exception {
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        Account account = new Account("Teszt Kft", "customer@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, "key", "P", LocalDate.of(2026, 12, 1),
                "{\"countryCode\":\"HU\"}", "{\"countryCode\":\"US\"}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("2392939883", "dhl", List.of("piece"), new BigDecimal("10000"), "HUF");

        CustomerInvoiceShipment freight = allocation(json, account, shipment, "2026-2", "9156",
                List.of(item("FREIGHT", "Csomagküldés szervezés EU-n kívülre", "9156")));
        CustomerInvoiceShipment customs = allocation(json, account, shipment, "2026-3", "4173",
                List.of(item("CUSTOMS_DUTY", "Import/export vám", "721"),
                        item("IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", "452"),
                        item("DD_HANDLING", "DDP ügyintézési díj", "3000")));

        ShipmentRepository shipments = mock(ShipmentRepository.class);
        ShipmentBillingSnapshotRepository snapshots = mock(ShipmentBillingSnapshotRepository.class);
        CustomerInvoiceShipmentRepository allocations = mock(CustomerInvoiceShipmentRepository.class);
        CustomerBillingBreakdownService breakdowns = mock(CustomerBillingBreakdownService.class);
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        when(shipments.findDetailedById(shipment.getId())).thenReturn(Optional.of(shipment));
        when(shipments.findAll(any(Specification.class), any(org.springframework.data.domain.Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(shipment)));
        when(snapshots.findByShipmentIdIn(anyCollection())).thenReturn(List.of());
        when(allocations.findAllByShipmentId(shipment.getId())).thenReturn(List.of(customs, freight));
        when(allocations.findByShipmentIdIn(anyCollection())).thenReturn(List.of(freight, customs));
        when(breakdowns.importedLines(eq(shipment.getId()), anyCollection())).thenReturn(List.of());
        when(breakdowns.parametersFromImportedData(shipment)).thenReturn(parameters(shipment));
        when(incremental.selectAll(anyCollection())).thenReturn(Map.of(shipment.getId(), new IncrementalBillingService.Selection(
                shipment, "HUF", List.of(), List.of(), parameters(shipment), BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, false, false, "ALL_RECEIVED_BILLED", List.of())));
        CustomerBillingPortalService service = new CustomerBillingPortalService(shipments, snapshots, breakdowns,
                mock(CustomerInvoiceRepository.class), allocations, mock(BillingReconciliationService.class), incremental,
                mock(BillingoSettingsRepository.class), mock(CustomerInvoiceCalculator.class), json);

        var row = service.shipmentPage(account, null, null, null, null, PageRequest.of(0, 20)).getContent().getFirst();
        var detail = service.shipmentDetail(account, shipment.getId());

        assertEquals(new BigDecimal("13329"), row.finalCustomerPrice());
        assertEquals(BigDecimal.ZERO, row.customerVat());
        assertEquals(new BigDecimal("13329"), row.grossCustomerPrice());
        assertNull(row.pendingCustomerPrice());
        assertEquals(List.of("2026-2", "2026-3"), row.invoices().stream().map(CustomerBillingPortalService.InvoiceSummary::invoiceNumber).toList());
        assertEquals(2, detail.issuedAllocations().size());
        assertEquals(new BigDecimal("13329"), detail.issuedNetTotal());
        assertEquals(new BigDecimal("13329"), detail.issuedGrossTotal());
        assertNull(detail.pendingNetTotal());
        assertEquals(new BigDecimal("9156"), detail.issuedAllocations().stream()
                .filter(value -> "2026-2".equals(value.invoice().invoiceNumber())).findFirst().orElseThrow().netTotal());
        assertEquals(new BigDecimal("4173"), detail.issuedAllocations().stream()
                .filter(value -> "2026-3".equals(value.invoice().invoiceNumber())).findFirst().orElseThrow().netTotal());
        var secondInvoiceItems = detail.issuedAllocations().stream()
                .filter(value -> "2026-3".equals(value.invoice().invoiceNumber())).findFirst().orElseThrow().items();
        assertEquals(new BigDecimal("721"), secondInvoiceItems.stream().filter(value -> "CUSTOMS_DUTY".equals(value.category()))
                .findFirst().orElseThrow().netAmount());
        assertEquals(new BigDecimal("452"), secondInvoiceItems.stream().filter(value -> "IMPORT_REGULATORY_FEES".equals(value.category()))
                .findFirst().orElseThrow().netAmount());
    }

    private static CustomerInvoiceShipment allocation(ObjectMapper json, Account account, Shipment shipment,
                                                        String number, String total,
                                                        List<CustomerInvoiceCalculator.InvoiceItem> items) throws Exception {
        BigDecimal amount = new BigDecimal(total);
        CustomerInvoice invoice = new CustomerInvoice(account, "HUF", "BS-" + number, "{}",
                json.writeValueAsString(items), "{}", amount, BigDecimal.ZERO, amount, amount,
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 9));
        CustomerInvoiceService.CustomerAllocation frozen = new CustomerInvoiceService.CustomerAllocation(
                items, amount, BigDecimal.ZERO, amount, List.of(), "2026-2".equals(number), "2026-3".equals(number));
        CustomerInvoiceShipment allocation = new CustomerInvoiceShipment(invoice, shipment, json.writeValueAsString(frozen));
        invoice.addShipment(allocation);
        invoice.issued(1, Math.abs(number.hashCode()), number, LocalDate.of(2026, 12, "2026-2".equals(number) ? 2 : 3));
        return allocation;
    }

    private static CustomerInvoiceCalculator.InvoiceItem item(String category, String description, String amount) {
        BigDecimal value = new BigDecimal(amount);
        return new CustomerInvoiceCalculator.InvoiceItem(category, description, value, "net", "EUK",
                BigDecimal.ZERO, value, BigDecimal.ZERO, value, List.of("2392939883"));
    }

    private static CustomerBillingBreakdownService.Parameters parameters(Shipment shipment) {
        return new CustomerBillingBreakdownService.Parameters(shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                "US", "94703", "P", "DDP", 1, List.of(), null, null, null, List.of());
    }
}
