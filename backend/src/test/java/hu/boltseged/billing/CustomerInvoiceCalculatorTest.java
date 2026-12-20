package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.shipment.Shipment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomerInvoiceCalculatorTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final CustomerInvoiceCalculator calculator = new CustomerInvoiceCalculator(json);

    @Test
    void euFreightUsesNetPriceAndAddsTwentySevenPercentCustomerVat() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("DE", "10115", "6329.00",
                new CustomerBillingBreakdownService.Item("FREIGHT", "Nemzetközi csomagszállítás", new BigDecimal("6329.00")));
        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings());
        assertTrue(result.errors().isEmpty());
        assertEquals(new BigDecimal("6329.00"), result.netTotal());
        assertEquals(new BigDecimal("1708.83"), result.vatTotal());
        assertEquals(new BigDecimal("8037.83"), result.grossTotal());
        assertEquals("27%", result.items().getFirst().vatCode());
        assertEquals("Csomagküldés szervezés EU-n belülre", result.items().getFirst().description());
        assertEquals(CustomerInvoiceCalculator.PORTAL_DETAILS_COMMENT, result.invoiceComment());
    }

    @Test
    void nonEuFreightUsesEukAndAddsExactExemptionComment() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("US", "94703", "7329.00",
                new CustomerBillingBreakdownService.Item("FREIGHT", "Nemzetközi csomagszállítás", new BigDecimal("7329.00")));
        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings());
        assertTrue(result.errors().isEmpty());
        assertEquals(new BigDecimal("0.00"), result.vatTotal());
        assertEquals("EUK", result.items().getFirst().vatCode());
        assertEquals("Csomagküldés szervezés EU-n kívülre", result.items().getFirst().description());
        assertEquals(CustomerInvoiceCalculator.EXPORT_EXEMPTION_COMMENT + "\n"
                + CustomerInvoiceCalculator.PORTAL_DETAILS_COMMENT, result.invoiceComment());
    }

    @Test
    void faroeIslandsFreightAndCustomsServicesUseNonEuEukTreatment() throws Exception {
        CustomerBillingBreakdown freight = breakdown("FO", "100", "15504",
                new CustomerBillingBreakdownService.Item("FREIGHT", "Nemzetközi csomagszállítás", new BigDecimal("15504")));
        CustomerInvoiceCalculator.Result freightResult = calculator.calculate(List.of(freight), settings());
        assertTrue(freightResult.errors().isEmpty());
        assertEquals(new BigDecimal("15504.00"), freightResult.netTotal());
        assertEquals("EUK", freightResult.items().getFirst().vatCode());
        assertEquals(new BigDecimal("0.00"), freightResult.vatTotal());

        CustomerBillingBreakdown service = breakdown("FO", "100", "3000",
                new CustomerBillingBreakdownService.Item("DD_HANDLING", "DDP ügyintézési díj", new BigDecimal("1000")),
                new CustomerBillingBreakdownService.Item("CUSTOMS_PERSONALIZED_CLEARANCE", "Személyre szabott vámügyintézés", new BigDecimal("1000")),
                new CustomerBillingBreakdownService.Item("CUSTOMS_WAREHOUSING", "Vámraktározás", new BigDecimal("1000")));
        CustomerInvoiceCalculator.Result serviceResult = calculator.calculate(List.of(service), settings());
        assertTrue(serviceResult.errors().isEmpty());
        assertEquals(List.of("EUK", "EUK", "EUK"), serviceResult.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::vatCode).toList());
        assertEquals(new BigDecimal("0.00"), serviceResult.vatTotal());
    }

    @Test
    void greenlandAlsoUsesNonEuWhileEuAndAmbiguousTerritoriesKeepTheirRules() {
        assertEquals(EuVatTerritory.Result.NON_EU, EuVatTerritory.resolve("FO", "100"));
        assertEquals(EuVatTerritory.Result.NON_EU, EuVatTerritory.resolve("GL", "3900"));
        for (String country : List.of("GI", "GG", "IM", "JE"))
            assertEquals(EuVatTerritory.Result.NON_EU, EuVatTerritory.resolve(country, ""));
        assertEquals(EuVatTerritory.Result.NON_EU, EuVatTerritory.resolve("US", "94703"));
        assertEquals(EuVatTerritory.Result.NON_EU, EuVatTerritory.resolve("GB", "SW1A"));
        assertEquals(EuVatTerritory.Result.EU, EuVatTerritory.resolve("DE", "10115"));
        assertEquals(EuVatTerritory.Result.REVIEW_REQUIRED, EuVatTerritory.resolve("ES", "35001"));
    }

    @Test
    void mixedEuAndNonEuFreightKeepsSeparateVatItems() throws Exception {
        var eu = breakdown("AT", "1010", "1000", new CustomerBillingBreakdownService.Item("FREIGHT", "Fuvar", new BigDecimal("1000")));
        var export = breakdown("US", "94703", "2000", new CustomerBillingBreakdownService.Item("FREIGHT", "Fuvar", new BigDecimal("2000")));
        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(eu, export), settings());
        assertTrue(result.errors().isEmpty());
        assertEquals(List.of("27%", "EUK"), result.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::vatCode).toList());
        assertEquals(List.of("Csomagküldés szervezés EU-n belülre", "Csomagküldés szervezés EU-n kívülre"),
                result.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::description).toList());
        assertEquals(new BigDecimal("3000.00"), result.netTotal());
        assertEquals(new BigDecimal("270.00"), result.vatTotal());
        assertEquals(new BigDecimal("3270.00"), result.grossTotal());
    }

    @Test
    void recognizedCustomsAndDdUseCentralTaxTreatmentWithoutPerCodeConfiguration() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("US", "94703", "21682",
                new CustomerBillingBreakdownService.Item("IMPORT_VAT", "Import ÁFA", new BigDecimal("18682")),
                new CustomerBillingBreakdownService.Item("DD_HANDLING", "DDP ügyintézési díj", new BigDecimal("3000")));
        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings());
        assertTrue(result.errors().isEmpty());
        assertEquals(new BigDecimal("21682.00"), result.netTotal());
        assertEquals(new BigDecimal("0.00"), result.vatTotal());
        assertEquals(new BigDecimal("21682.00"), result.grossTotal());
        assertEquals(List.of("TAM", "EUK"), result.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::vatCode).toList());
    }

    @Test
    void customsDutyRegulatoryFeesAndImportVatRemainSeparateAndGroupAcrossShipments() {
        var parameters = new CustomerBillingBreakdownService.Parameters("1", LocalDate.of(2026, 12, 1),
                "US", "32405", "P", "DDP", 1, List.of(), null, null, null, List.of());
        var first = new CustomerInvoiceCalculator.Source(List.of(
                new CustomerBillingBreakdownService.Item("CUSTOMS_DUTY", "Import/export vám", new BigDecimal("721")),
                new CustomerBillingBreakdownService.Item("IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", new BigDecimal("452")),
                new CustomerBillingBreakdownService.Item("DD_HANDLING", "DDP ügyintézési díj", new BigDecimal("3000"))),
                parameters, "2392939883", new BigDecimal("4173"));
        var second = new CustomerInvoiceCalculator.Source(List.of(
                new CustomerBillingBreakdownService.Item("IMPORT_REGULATORY_FEES", "Egyéb import hatósági díjak", new BigDecimal("100")),
                new CustomerBillingBreakdownService.Item("IMPORT_VAT", "Import ÁFA", new BigDecimal("500"))),
                parameters, "OTHER", new BigDecimal("600"));

        CustomerInvoiceCalculator.Result result = calculator.calculateSources(List.of(first, second), settings());

        assertTrue(result.errors().isEmpty());
        assertEquals(new BigDecimal("4773.00"), result.netTotal());
        assertEquals(List.of("CUSTOMS_DUTY", "IMPORT_REGULATORY_FEES", "DD_HANDLING", "IMPORT_VAT"),
                result.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::category).toList());
        var regulatory = result.items().stream().filter(item -> "IMPORT_REGULATORY_FEES".equals(item.category()))
                .findFirst().orElseThrow();
        assertEquals(new BigDecimal("552.00"), regulatory.netAmount());
        assertEquals(List.of("2392939883", "OTHER"), regulatory.trackingNumbers());
        assertEquals("TAM", regulatory.vatCode());
    }

    @Test
    void euDdHandlingUsesDestinationBasedTwentySevenPercentVat() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("HU", "1051", "3000",
                new CustomerBillingBreakdownService.Item("DD_HANDLING", "DDP ügyintézési díj", new BigDecimal("3000")));

        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings());

        assertTrue(result.errors().isEmpty());
        assertEquals("27%", result.items().getFirst().vatCode());
        assertEquals(new BigDecimal("810.00"), result.vatTotal());
        assertEquals(new BigDecimal("3810.00"), result.grossTotal());
    }

    @Test
    void wjAndWkUseTheSameDestinationBasedServiceVatPolicyAsDd() throws Exception {
        CustomerBillingBreakdown eu = breakdown("DE", "10115", "3000",
                new CustomerBillingBreakdownService.Item("CUSTOMS_PERSONALIZED_CLEARANCE", "Személyre szabott vámügyintézés", new BigDecimal("1000")),
                new CustomerBillingBreakdownService.Item("CUSTOMS_WAREHOUSING", "Vámraktározás", new BigDecimal("2000")));
        CustomerBillingBreakdown nonEu = breakdown("US", "94703", "3000",
                new CustomerBillingBreakdownService.Item("CUSTOMS_PERSONALIZED_CLEARANCE", "Személyre szabott vámügyintézés", new BigDecimal("1000")),
                new CustomerBillingBreakdownService.Item("CUSTOMS_WAREHOUSING", "Vámraktározás", new BigDecimal("2000")));

        CustomerInvoiceCalculator.Result euResult = calculator.calculate(List.of(eu), settings());
        CustomerInvoiceCalculator.Result nonEuResult = calculator.calculate(List.of(nonEu), settings());

        assertTrue(euResult.errors().isEmpty());
        assertEquals(List.of("27%", "27%"), euResult.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::vatCode).toList());
        assertEquals(new BigDecimal("810.00"), euResult.vatTotal());
        assertTrue(nonEuResult.errors().isEmpty());
        assertEquals(List.of("EUK", "EUK"), nonEuResult.items().stream().map(CustomerInvoiceCalculator.InvoiceItem::vatCode).toList());
        assertEquals(new BigDecimal("0.00"), nonEuResult.vatTotal());
    }

    @Test
    void missingUnknownCategoryTaxMappingBlocksIssuance() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("US", "94703", "1000",
                new CustomerBillingBreakdownService.Item("OTHER", "Ismeretlen", new BigDecimal("1000")));
        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings());
        assertTrue(result.errors().stream().anyMatch(value -> value.contains("nincs jóváhagyott")));
        assertFalse(result.errors().stream().anyMatch(value -> value.contains("kerekítés")));
    }

    @Test
    void mismatchedVatCodeAndPercentBlocksIssuance() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("HU", "1051", "1000",
                new CustomerBillingBreakdownService.Item("OTHER", "Egyéb", new BigDecimal("1000")));
        BillingoSettings settings = settings();
        when(settings.otherTax()).thenReturn(new BillingoSettings.Tax("27%", BigDecimal.ZERO));

        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings);

        assertTrue(result.errors().stream().anyMatch(value -> value.contains("nem egyezik")));
    }

    @Test
    void specialVatCodeWithPositivePercentBlocksIssuance() throws Exception {
        CustomerBillingBreakdown breakdown = breakdown("US", "94703", "1000",
                new CustomerBillingBreakdownService.Item("OTHER", "Egyéb", new BigDecimal("1000")));
        BillingoSettings settings = settings();
        when(settings.otherTax()).thenReturn(new BillingoSettings.Tax("EUK", new BigDecimal("27")));

        CustomerInvoiceCalculator.Result result = calculator.calculate(List.of(breakdown), settings);

        assertTrue(result.errors().stream().anyMatch(value -> value.contains("csak 0%")));
    }

    private CustomerBillingBreakdown breakdown(String country, String postalCode, String total,
                                                CustomerBillingBreakdownService.Item... items) throws Exception {
        CustomerBillingBreakdown breakdown = mock(CustomerBillingBreakdown.class);
        Shipment shipment = mock(Shipment.class);
        when(shipment.getMasterTrackingNumber()).thenReturn(country + postalCode);
        when(breakdown.getShipment()).thenReturn(shipment);
        when(breakdown.getTotalAmount()).thenReturn(new BigDecimal(total));
        when(breakdown.getItemsJson()).thenReturn(json.writeValueAsString(List.of(items)));
        when(breakdown.getParametersJson()).thenReturn(json.writeValueAsString(new CustomerBillingBreakdownService.Parameters(
                country + postalCode, LocalDate.of(2026, 12, 1), country, postalCode, "P", null, 1,
                List.of(), null, null, null, List.of())));
        return breakdown;
    }

    private BillingoSettings settings() {
        BillingoSettings settings = mock(BillingoSettings.class);
        when(settings.freightTax()).thenReturn(new BillingoSettings.Tax(null, null));
        when(settings.customsDutyTax()).thenReturn(new BillingoSettings.Tax(null, null));
        when(settings.importVatTax()).thenReturn(new BillingoSettings.Tax(null, null));
        when(settings.ddHandlingTax()).thenReturn(new BillingoSettings.Tax(null, null));
        when(settings.otherTax()).thenReturn(new BillingoSettings.Tax(null, null));
        return settings;
    }
}
