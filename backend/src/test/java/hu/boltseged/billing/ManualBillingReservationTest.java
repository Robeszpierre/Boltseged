package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.*;
import hu.boltseged.billing.reconciliation.*;
import hu.boltseged.shipment.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ManualBillingReservationTest {
    @Test
    void manualBillingCannotBypassActiveBillingoReservation() {
        Account account = new Account("Minta Kft", "test@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, "key", "P", LocalDate.now(), "{}", "{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("123", "dhl", List.of("piece"), BigDecimal.TEN, "HUF");
        ShipmentRepository shipmentRepository = mock(ShipmentRepository.class);
        AccountRepository accountRepository = mock(AccountRepository.class);
        DhlInvoiceShipmentLineRepository lineRepository = mock(DhlInvoiceShipmentLineRepository.class);
        ShipmentBillingSnapshotRepository snapshotRepository = mock(ShipmentBillingSnapshotRepository.class);
        CustomerInvoiceShipmentRepository reservations = mock(CustomerInvoiceShipmentRepository.class);
        when(shipmentRepository.findAllById(List.of(shipment.getId()))).thenReturn(List.of(shipment));
        when(accountRepository.findAllByIdForBillingUpdate(List.of(account.getId()))).thenReturn(List.of(account));
        when(shipmentRepository.findAllForBillingByIdIn(List.of(shipment.getId()))).thenReturn(List.of(shipment));
        ShipmentBillingSnapshot snapshot = mock(ShipmentBillingSnapshot.class);
        when(snapshot.getShipment()).thenReturn(shipment);
        when(snapshotRepository.findByShipmentIdIn(List.of(shipment.getId()))).thenReturn(List.of(snapshot));
        when(reservations.existsByShipmentId(shipment.getId())).thenReturn(true);
        BillingReconciliationService service = new BillingReconciliationService(shipmentRepository, accountRepository,
                lineRepository, snapshotRepository, new ObjectMapper(), new BigDecimal("1000"), reservations,
                mock(CustomerBillingBreakdownService.class));

        assertThrows(ResponseStatusException.class, () -> service.markInvoiced(List.of(shipment.getId()), account));
        verify(shipmentRepository, never()).saveAll(any());
    }
}
