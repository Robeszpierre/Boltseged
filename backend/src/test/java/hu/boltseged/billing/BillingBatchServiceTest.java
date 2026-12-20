package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine;
import hu.boltseged.shipment.*;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BillingBatchServiceTest {
    @Test
    void globalPreviewGroupsEveryEligibleAccountAndCurrencyAndDoesNotCallBillingoIssuance() {
        ShipmentRepository shipments = mock(ShipmentRepository.class);
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        CustomerInvoiceService invoiceService = mock(CustomerInvoiceService.class);
        CustomerInvoiceRepository invoices = mock(CustomerInvoiceRepository.class);
        BillingBatchRepository batches = mock(BillingBatchRepository.class);
        BillingBatchItemRepository items = mock(BillingBatchItemRepository.class);
        BillingoSettingsRepository settings = mock(BillingoSettingsRepository.class);
        BillingoSettings configured = mock(BillingoSettings.class);
        when(configured.isAutomaticEmail()).thenReturn(true);
        when(settings.findById((short) 1)).thenReturn(Optional.of(configured));

        Account first = new Account("Első Kft", "first@example.com", "hash", "CUSTOMER");
        Account second = new Account(null, "second@example.com", "hash", "CUSTOMER");
        second.updateCompanyProfile(null, null, null, "Nagy Anna Mária");
        Account excluded = new Account("Saját Kft", "own@example.com", "hash", "CUSTOMER");
        excluded.setCustomerBillingExcluded(true);
        Shipment firstHuf = shipment(first, "HUF", "A-HUF");
        Shipment firstEur = shipment(first, "EUR", "A-EUR");
        Shipment secondHuf = shipment(second, "HUF", "B-HUF");
        Shipment own = shipment(excluded, "HUF", "OWN");
        List<Shipment> all = List.of(firstHuf, firstEur, secondHuf, own);
        when(shipments.findAll(any(Sort.class))).thenReturn(all);

        Map<UUID, IncrementalBillingService.Selection> selections = new HashMap<>();
        all.forEach(shipment -> selections.put(shipment.getId(), selection(shipment)));
        when(incremental.selectAll(all)).thenReturn(selections);
        LocalDate date = LocalDate.of(2026, 12, 19);
        when(invoiceService.preview(anyCollection(), eq(date))).thenReturn(List.of(
                preview(first, "HUF", firstHuf, date), preview(first, "EUR", firstEur, date),
                preview(second, "HUF", secondHuf, date)));
        when(batches.existsByStatusIn(anyCollection())).thenReturn(false);

        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        BillingBatchService service = new BillingBatchService(shipments, incremental, invoiceService, invoices,
                batches, items, settings, new ObjectMapper().findAndRegisterModules(), new TransactionTemplate(tx));

        BillingBatchService.BatchView view = service.preview(new Account("Admin", "admin@example.com", "hash", "ADMIN"), date);

        assertEquals(2, view.distinctCustomers());
        assertEquals(3, view.totalInvoices());
        assertEquals(3, view.distinctShipments());
        assertTrue(view.automaticEmail());
        assertTrue(view.items().stream().anyMatch(item -> "Nagy Anna Mária".equals(item.customerDisplayName())
                && "second@example.com".equals(item.email())));
        assertEquals(1, view.skipped().size());
        assertTrue(view.skipped().getFirst().reasons().stream().anyMatch(reason -> reason.contains("kizárt")));
        verify(invoiceService, never()).prepare(anyCollection(), any());
        verify(invoiceService, never()).issue(any(), any());
    }

    private static Shipment shipment(Account account, String currency, String tracking) {
        Shipment shipment = new Shipment(account, UUID.randomUUID().toString(), "P", LocalDate.of(2026, 12, 1),
                "{\"countryCode\":\"HU\"}", "{\"countryCode\":\"US\"}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete(tracking, "provider", List.of("piece"), new BigDecimal("100"), currency);
        return shipment;
    }

    private static IncrementalBillingService.Selection selection(Shipment shipment) {
        DhlInvoiceShipmentLine line = mock(DhlInvoiceShipmentLine.class);
        when(line.getId()).thenReturn(UUID.randomUUID());
        return new IncrementalBillingService.Selection(shipment, shipment.getCurrency(), List.of(line),
                List.of(new CustomerBillingBreakdownService.Item("FREIGHT", "Fuvar", new BigDecimal("1100"))),
                new CustomerBillingBreakdownService.Parameters(shipment.getMasterTrackingNumber(), shipment.getShipDate(),
                        "US", "94703", "P", null, 1, List.of(), null, null, null, List.of()),
                new BigDecimal("100"), new BigDecimal("1000"), BigDecimal.ZERO, new BigDecimal("1100"),
                true, false, "UNBILLED", List.of());
    }

    private static CustomerInvoiceService.Preview preview(Account account, String currency, Shipment shipment, LocalDate date) {
        return new CustomerInvoiceService.Preview(null, null, account.getId(), account.getDisplayName(),
                account.getCompanyName(), account.getBillingName(), account.getContactName(), account.getEmail(),
                account.getTaxNumber(), null, currency,
                date, date.plusDays(8), List.of(new CustomerInvoiceService.ShipmentPreview(shipment.getId(),
                shipment.getMasterTrackingNumber(), shipment.getShipDate(), new BigDecimal("1100"), currency, List.of(), "UNBILLED")),
                List.of(), new BigDecimal("1100"), new BigDecimal("1100"), BigDecimal.ZERO,
                new BigDecimal("1100"), null, List.of());
    }
}
