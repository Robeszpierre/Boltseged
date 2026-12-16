package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.ShipmentBillingSnapshotRepository;
import hu.boltseged.billing.reconciliation.BillingReconciliationService;
import hu.boltseged.shipment.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class CustomerBillingPortalSecurityTest {
    @Test
    void invoiceDetailAndCsvAreTenantScoped() {
        Account owner = new Account("Owner", "owner@example.com", "hash", "CUSTOMER");
        Account attacker = new Account("Other", "other@example.com", "hash", "CUSTOMER");
        CustomerInvoice invoice = new CustomerInvoice(owner, "HUF", "BS-550e8400e29b41d4a716446655440000",
                "{}", "[]", "{}", BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.TEN,
                LocalDate.now(), LocalDate.now().plusDays(8));
        invoice.issued(1, 2, "2026-000001", LocalDate.now());
        CustomerInvoiceRepository invoiceRepository = mock(CustomerInvoiceRepository.class);
        when(invoiceRepository.findDetailedById(invoice.getId())).thenReturn(Optional.of(invoice));
        CustomerBillingPortalService service = new CustomerBillingPortalService(mock(ShipmentRepository.class),
                mock(ShipmentBillingSnapshotRepository.class), mock(CustomerBillingBreakdownService.class),
                invoiceRepository, mock(CustomerInvoiceShipmentRepository.class), mock(BillingReconciliationService.class),
                mock(IncrementalBillingService.class),
                mock(BillingoSettingsRepository.class), mock(CustomerInvoiceCalculator.class),
                new ObjectMapper().findAndRegisterModules());

        assertThrows(ResponseStatusException.class, () -> service.invoiceDetail(attacker, invoice.getId()));
        assertThrows(ResponseStatusException.class, () -> service.invoiceCsv(attacker, invoice.getId()));
    }
}
