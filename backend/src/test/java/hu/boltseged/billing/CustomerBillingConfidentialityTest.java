package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.billing.reconciliation.DhlInvoiceCharge;
import hu.boltseged.billing.reconciliation.DhlInvoiceImport;
import hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class CustomerBillingConfidentialityTest {
    @Test
    void customerShipmentDtoContainsNoInternalCostOrMarkupFields() throws Exception {
        var dto = new CustomerBillingPortalService.ShipmentBillingRow(UUID.randomUUID(), "8528284391",
                LocalDate.of(2026, 11, 1), "US", "P", "DDP", 1, new BigDecimal("9470"),
                new BigDecimal("31035"), BigDecimal.ZERO, new BigDecimal("31035"),
                "HUF", "READY", null, null, null, null, null, List.of());
        String serialized = new ObjectMapper().findAndRegisterModules().writeValueAsString(dto);
        assertFalse(serialized.contains("dhlEstimatedCost"));
        assertFalse(serialized.contains("actualDhl"));
        assertFalse(serialized.contains("markup"));
        assertFalse(serialized.contains("pricingType"));
        assertFalse(serialized.contains("margin"));
        assertTrue(serialized.contains("finalCustomerPrice"));
        assertTrue(serialized.contains("customerVat"));
        assertTrue(serialized.contains("grossCustomerPrice"));

        var parameters = new CustomerBillingBreakdownService.Parameters("8528284391", LocalDate.of(2026, 11, 1),
                "US", "94703", "P", "DAP", 1,
                List.of(new CustomerBillingBreakdownService.PackageParameter(1, BigDecimal.ONE,
                        BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, "kg", "cm")),
                new BigDecimal("1.2"), null, new BigDecimal("1.2"), List.of("FUEL SURCHARGE"));
        var detail = new CustomerBillingPortalService.ShipmentBillingDetail(dto, "HU", List.of(), parameters,
                List.of(), List.of(), List.of(), null, null, null, null, null, null);
        String detailJson = new ObjectMapper().findAndRegisterModules().writeValueAsString(detail);
        assertTrue(detailJson.contains("measuredWeight"));
        assertFalse(detailJson.contains("rawRow"));
        assertFalse(detailJson.contains("weightCharge"));
        assertFalse(detailJson.contains("amountExclVat"));
    }

    @Test
    void freightDisplayBreakdownIncludesMarkupOnlyInsideBaseAndKeepsExactCustomerTotal() {
        var freight = new CustomerBillingPortalService.CustomerPriceItem("FREIGHT",
                "Csomagküldés szervezés EU-n belülre", new BigDecimal("9353.00"),
                new BigDecimal("2525.31"), new BigDecimal("11878.31"));
        var customs = new CustomerBillingPortalService.CustomerPriceItem("CUSTOMS_DUTY", "Vám",
                new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("100.00"));
        var dd = new CustomerBillingPortalService.CustomerPriceItem("DD_HANDLING", "DDP ügyintézési díj",
                new BigDecimal("3000.00"), BigDecimal.ZERO, new BigDecimal("3000.00"));
        DhlInvoiceShipmentLine line = new DhlInvoiceShipmentLine(mock(DhlInvoiceImport.class), null, "123",
                LocalDate.of(2026, 11, 1), "P", "EXPRESS WORLDWIDE", 1, "HUF", new BigDecimal("8353"),
                new BigDecimal("8353"), BigDecimal.ZERO, new BigDecimal("7000"), new BigDecimal("1353"),
                "FREIGHT", "MATCHED", UUID.randomUUID().toString(), "{}");
        line.addCharge(new DhlInvoiceCharge(line, 1, "FF", "FUEL SURCHARGE", new BigDecimal("1000"),
                null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("1000")));
        line.addCharge(new DhlInvoiceCharge(line, 2, "RA", "REMOTE AREA", new BigDecimal("500"),
                null, BigDecimal.ZERO, new BigDecimal("100"), new BigDecimal("400")));
        line.addCharge(new DhlInvoiceCharge(line, 3, "ADJ", "SERVICE ADJUSTMENT", new BigDecimal("-50"),
                null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("-50")));

        List<CustomerBillingPortalService.CustomerPriceItem> result = CustomerBillingPortalService
                .itemizeFreight(List.of(freight, customs, dd), List.of(line));

        assertEquals(new BigDecimal("8003.00"), result.getFirst().netAmount());
        assertEquals("Csomagküldés szervezés EU-n belülre", result.getFirst().description());
        assertEquals(new BigDecimal("9353.00"), result.stream()
                .filter(item -> item.category().startsWith("FREIGHT"))
                .map(CustomerBillingPortalService.CustomerPriceItem::netAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(List.of(new BigDecimal("1000.00"), new BigDecimal("400.00"), new BigDecimal("-50.00")),
                result.stream().filter(item -> "FREIGHT_SURCHARGE".equals(item.category()))
                        .map(CustomerBillingPortalService.CustomerPriceItem::netAmount).toList());
        assertEquals(new BigDecimal("2525.31"), result.stream()
                .filter(item -> item.category().startsWith("FREIGHT"))
                .map(CustomerBillingPortalService.CustomerPriceItem::vatAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(new BigDecimal("11878.31"), result.stream()
                .filter(item -> item.category().startsWith("FREIGHT"))
                .map(CustomerBillingPortalService.CustomerPriceItem::grossAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertSame(customs, result.stream().filter(item -> "CUSTOMS_DUTY".equals(item.category())).findFirst().orElseThrow());
        assertSame(dd, result.stream().filter(item -> "DD_HANDLING".equals(item.category())).findFirst().orElseThrow());
        assertTrue(result.stream().noneMatch(item -> item.description().toLowerCase().contains("markup")));
    }
}
