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
import static org.mockito.Mockito.*;

class CustomerBillingBreakdownServiceTest {
    @Test
    void createsImmutableCustomerFacing31035BreakdownWithoutRawDhlAmounts() {
        CustomerBillingBreakdownRepository repository = mock(CustomerBillingBreakdownRepository.class);
        DhlInvoiceShipmentLineRepository lines = mock(DhlInvoiceShipmentLineRepository.class);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        CustomerBillingBreakdownService service = new CustomerBillingBreakdownService(repository, lines, json);
        Account account = new Account("Test Kft", "test@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, "key", "P", LocalDate.of(2026, 11, 1), "{}", "{\"countryCode\":\"US\"}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN)));
        shipment.complete("8528284391", "dhl", List.of("piece"), new BigDecimal("8470"), "HUF");
        shipment.setCustoms("{\"incoterm\":\"DDP\"}");

        DhlInvoiceShipmentLine freight = line(shipment, "FREIGHT", "8353");
        DhlInvoiceShipmentLine duties = line(shipment, "DUTIES_TAXES", "20682");
        duties.addCharge(new DhlInvoiceCharge(duties, 1, "XB", "IMPORT/EXPORT ÁFA", new BigDecimal("18682"), null,
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("18682")));
        duties.addCharge(new DhlInvoiceCharge(duties, 2, "DD", "DUTY TAX PAID", new BigDecimal("2000"), null,
                BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("2000")));
        when(lines.findByShipmentId(shipment.getId())).thenReturn(List.of(freight, duties));
        when(repository.findByShipmentId(shipment.getId())).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        ShipmentBillingSnapshot snapshot = mock(ShipmentBillingSnapshot.class);
        when(snapshot.getShipment()).thenReturn(shipment); when(snapshot.getCurrency()).thenReturn("HUF");
        when(snapshot.getActualFreightCost()).thenReturn(new BigDecimal("8353"));
        when(snapshot.getActualOtherCost()).thenReturn(BigDecimal.ZERO);
        when(snapshot.getActualDutiesTaxesCost()).thenReturn(new BigDecimal("20682"));
        when(snapshot.getShipmentMarkup()).thenReturn(new BigDecimal("1000"));
        when(snapshot.getDutyTaxPaidCost()).thenReturn(new BigDecimal("2000"));
        when(snapshot.getDutyTaxPaidMarkup()).thenReturn(new BigDecimal("1000"));
        when(snapshot.getFinalCustomerPrice()).thenReturn(new BigDecimal("31035"));
        when(snapshot.usesNetPricingBasis()).thenReturn(true);

        CustomerBillingBreakdown result = service.ensure(snapshot);

        assertEquals(new BigDecimal("9353.00"), result.getFreightAmount());
        assertEquals(new BigDecimal("18682.00"), result.getImportVatAmount());
        assertEquals(new BigDecimal("3000.00"), result.getDdHandlingAmount());
        assertEquals(new BigDecimal("31035.00"), result.getTotalAmount());
        assertFalse(result.getItemsJson().contains("actualDhl"));
        assertFalse(result.getItemsJson().contains("markup"));
        assertFalse(result.getItemsJson().contains("margin"));
    }

    @Test
    void extractsShipmentLevelDhlWeightFromRawRowAndKeepsDeclaredPackagesSeparate() {
        CustomerBillingBreakdownRepository repository = mock(CustomerBillingBreakdownRepository.class);
        DhlInvoiceShipmentLineRepository lines = mock(DhlInvoiceShipmentLineRepository.class);
        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        CustomerBillingBreakdownService service = new CustomerBillingBreakdownService(repository, lines, json);
        Account account = new Account("Test Kft", "weight@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, "weight-key", "P", LocalDate.of(2026, 11, 1), "{}",
                "{\"countryCode\":\"US\"}", List.of(
                new Shipment.PackageInput(new BigDecimal("1.2"), new BigDecimal("20"), new BigDecimal("10"), new BigDecimal("5")),
                new Shipment.PackageInput(new BigDecimal("1.3"), new BigDecimal("30"), new BigDecimal("20"), new BigDecimal("10"))));
        DhlInvoiceShipmentLine measured = new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, "123",
                LocalDate.of(2026, 11, 1), "P", "EXPRESS WORLDWIDE", 2, "HUF", BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.ZERO, new BigDecimal("9999"), BigDecimal.ZERO,
                "FREIGHT", "MATCHED", UUID.randomUUID().toString(),
                "{\"Weight Flag\":\"B\",\"Weight (kg)\":\"3.50\",\"Dimensions\":\"\"}");
        measured.addCharge(new DhlInvoiceCharge(measured, 1, "FF", "FUEL SURCHARGE", BigDecimal.ONE,
                null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE));
        measured.addCharge(new DhlInvoiceCharge(measured, 2, "XX", "SECURITY SURCHARGE", BigDecimal.ONE,
                null, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE));
        when(lines.findByShipmentId(shipment.getId())).thenReturn(List.of(measured));

        CustomerBillingBreakdownService.Parameters parameters = service.parametersFromImportedData(shipment);

        assertEquals(2, parameters.packages().size());
        assertEquals(new BigDecimal("3.5"), parameters.measuredWeight());
        assertEquals(new BigDecimal("3.5"), parameters.chargeableWeight());
        assertNull(parameters.volumetricWeight());
        assertEquals(List.of("FUEL SURCHARGE", "SECURITY SURCHARGE"), parameters.surchargeDescriptions());

        DhlInvoiceShipmentLine volumetric = new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, "123",
                LocalDate.of(2026, 11, 1), "P", "EXPRESS WORLDWIDE", 2, "HUF", BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.ZERO, new BigDecimal("8888"), BigDecimal.ZERO,
                "FREIGHT", "MATCHED", UUID.randomUUID().toString(),
                "{\"Weight Flag\":\"W\",\"Weight (kg)\":\"4.25\"}");
        CustomerBillingBreakdownService.Parameters volumetricParameters = service.parameters(shipment, List.of(volumetric));
        assertNull(volumetricParameters.measuredWeight());
        assertEquals(new BigDecimal("4.25"), volumetricParameters.volumetricWeight());
        assertEquals(new BigDecimal("4.25"), volumetricParameters.chargeableWeight());
    }

    private DhlInvoiceShipmentLine line(Shipment shipment, String classification, String amount) {
        return new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), shipment, shipment.getMasterTrackingNumber(),
                LocalDate.of(2026, 10, 28), "P", "Product", 1, "HUF", new BigDecimal(amount),
                new BigDecimal(amount), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                classification, "MATCHED", UUID.randomUUID().toString(), "{}");
    }
}
