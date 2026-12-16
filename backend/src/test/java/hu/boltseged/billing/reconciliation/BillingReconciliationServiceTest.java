package hu.boltseged.billing.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.account.Account;
import hu.boltseged.shipment.Shipment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BillingReconciliationServiceTest {
    private final BillingReconciliationService service = new BillingReconciliationService(null, null, null, null,
            new ObjectMapper(), new BigDecimal("1000"));

    @Test
    void freightAndMarginUseDhlNetWhileTaxAndGrossRemainAuditable() {
        Shipment shipment = shipment("FIXED", "1000", false);
        DhlInvoiceImport invoice = new DhlInvoiceImport("NET1", null, "NET1", "NET1", "INVOICE",
                LocalDate.now(), LocalDate.now(), "HUF", "A", "net.csv", "1".repeat(64),
                null, null, null, null);
        DhlInvoiceShipmentLine freight = new DhlInvoiceShipmentLine(invoice, shipment, "123", LocalDate.now(),
                "P", "EXPRESS", 1, "HUF", new BigDecimal("6329"), new BigDecimal("8038"),
                new BigDecimal("1709"), null, null, "FREIGHT", "MATCHED", "NET1", "{}");

        var value = service.calculate(shipment, List.of(freight), null);

        assertEquals(new BigDecimal("6329.00"), value.actualFreightCost());
        assertEquals(new BigDecimal("6329.00"), value.dhlNetAmount());
        assertEquals(new BigDecimal("1709.00"), value.dhlTaxAmount());
        assertEquals(new BigDecimal("8038.00"), value.actualDhlTotal());
        assertEquals(new BigDecimal("7329.00"), value.finalCustomerPrice());
        assertEquals(new BigDecimal("1000.00"), value.totalMargin());
    }

    @Test
    void verifiedFixedPricingExampleAppliesShipmentAndDdMarkupOnce() {
        Shipment shipment = shipment("FIXED", "1000", true);
        DhlInvoiceShipmentLine freight = line(shipment, "BUDR000820702", "P", "EXPRESS WORLDWIDE", "8353", "HUF");
        DhlInvoiceShipmentLine duties = line(shipment, "BUDIR00452196", "Z", "DUTIES & TAXES", "20682", "HUF");
        duties.addCharge(new DhlInvoiceCharge(duties, 3, "XB", "IMPORT VAT", new BigDecimal("18682"), null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("18682")));
        duties.addCharge(new DhlInvoiceCharge(duties, 7, "DD", "DUTY TAX PAID", new BigDecimal("2000"), null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("2000")));

        var value = service.calculate(shipment, List.of(freight, duties), null);
        assertEquals(new BigDecimal("8353.00"), value.actualFreightCost());
        assertEquals(new BigDecimal("20682.00"), value.actualDutiesTaxesCost());
        assertEquals(new BigDecimal("29035.00"), value.actualDhlTotal());
        assertEquals(new BigDecimal("1000.00"), value.shipmentMarkup());
        assertEquals(new BigDecimal("2000.00"), value.dutyTaxPaidCost());
        assertEquals(new BigDecimal("1000.00"), value.dutyTaxPaidMarkup());
        assertEquals(new BigDecimal("31035.00"), value.finalCustomerPrice());
        assertEquals(new BigDecimal("2000.00"), value.totalMargin());
    }

    @Test
    void excludedAccountKeepsActualCostsButHasNoMarkupMarginOrBillableAmount() {
        Shipment shipment = shipment("FIXED", "1000", true);
        shipment.getAccount().setCustomerBillingExcluded(true);
        DhlInvoiceShipmentLine freight = line(shipment, "R1", "P", "EXPRESS", "8353", "HUF");
        DhlInvoiceShipmentLine duties = line(shipment, "I1", "Z", "DUTIES & TAXES", "20682", "HUF");
        duties.addCharge(new DhlInvoiceCharge(duties, 2, "DD", "DUTY TAX PAID",
                new BigDecimal("2000"), null, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("2000")));

        var excluded = service.calculate(shipment, List.of(freight, duties), null);
        assertEquals(new BigDecimal("29035.00"), excluded.actualDhlTotal());
        assertEquals(new BigDecimal("0.00"), excluded.shipmentMarkup());
        assertEquals(new BigDecimal("0.00"), excluded.dutyTaxPaidMarkup());
        assertNull(excluded.finalCustomerPrice());
        assertNull(excluded.totalMargin());
        assertTrue(excluded.customerBillingExcluded());

        shipment.getAccount().setCustomerBillingExcluded(false);
        var restored = service.calculate(shipment, List.of(freight, duties), null);
        assertEquals(new BigDecimal("31035.00"), restored.finalCustomerPrice());
        assertEquals(new BigDecimal("2000.00"), restored.totalMargin());
    }

    @Test
    void excludingFinalizedShipmentPreservesSnapshotAndRequiresReview() {
        Shipment shipment = shipment("FIXED", "1000", false);
        DhlInvoiceShipmentLine freight = line(shipment, "R1", "P", "EXPRESS", "8000", "HUF");
        var initial = service.calculate(shipment, List.of(freight), null);
        ShipmentBillingSnapshot snapshot = new ShipmentBillingSnapshot(shipment, initial, UUID.randomUUID());
        shipment.getAccount().setCustomerBillingExcluded(true);

        var excluded = service.calculate(shipment, List.of(freight), snapshot);

        assertEquals("REVIEW_REQUIRED", excluded.reconciliationStatus());
        assertEquals(new BigDecimal("9000.00"), excluded.finalizedCustomerPrice());
        assertEquals(new BigDecimal("9000.00"), snapshot.getFinalCustomerPrice());
        assertNull(excluded.finalCustomerPrice());

        snapshot.billed(UUID.randomUUID());
        shipment.invoice();
        var historical = service.calculate(shipment, List.of(freight), snapshot);
        assertEquals(new BigDecimal("9000.00"), historical.finalizedCustomerPrice());
        assertEquals(new BigDecimal("9000.00"), snapshot.getFinalCustomerPrice());
    }

    @Test
    void excludedAccountIsRejectedByFinalizationAndBulkBilling() {
        var shipmentRepository = mock(hu.boltseged.shipment.ShipmentRepository.class);
        var accountRepository = mock(hu.boltseged.account.AccountRepository.class);
        var lineRepository = mock(DhlInvoiceShipmentLineRepository.class);
        var snapshotRepository = mock(ShipmentBillingSnapshotRepository.class);
        BillingReconciliationService guarded = new BillingReconciliationService(shipmentRepository, accountRepository,
                lineRepository, snapshotRepository, new ObjectMapper(), new BigDecimal("1000"));
        Shipment shipment = shipment("FIXED", "1000", false);
        shipment.complete("123", "dhl", List.of("piece"), new BigDecimal("8000"), "HUF");
        shipment.getAccount().setCustomerBillingExcluded(true);
        when(shipmentRepository.findDetailedById(shipment.getId())).thenReturn(Optional.of(shipment));
        when(shipmentRepository.findAllById(anyCollection())).thenReturn(List.of(shipment));
        when(accountRepository.findByIdForBillingUpdate(shipment.getAccount().getId())).thenReturn(Optional.of(shipment.getAccount()));
        when(accountRepository.findAllByIdForBillingUpdate(anyCollection())).thenReturn(List.of(shipment.getAccount()));

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> guarded.finalizeBilling(shipment.getId(), new Account("Admin", "admin@example.com", "hash", "ADMIN")));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> guarded.markInvoiced(List.of(shipment.getId()), new Account("Admin", "admin@example.com", "hash", "ADMIN")));
        assertEquals("UNBILLED", shipment.getBillingStatus());
        verifyNoInteractions(lineRepository);
    }

    @Test
    void dutiesOnlyDoesNotApplyNormalShipmentMarkup() {
        Shipment shipment = shipment("FIXED", "1000", true);
        var value = service.calculate(shipment,
                List.of(line(shipment, "BUDIR1", "Z", "DUTIES & TAXES", "5000", "HUF")), null);
        assertEquals("DUTIES_ONLY", value.reconciliationStatus());
        assertEquals(new BigDecimal("0.00"), value.shipmentMarkup());
        assertNull(value.finalCustomerPrice());
    }

    @Test
    void fullyReversedDdRemovesExtraMarkup() {
        Shipment shipment = shipment("FIXED", "1000", true);
        DhlInvoiceShipmentLine freight = line(shipment, "R1", "P", "EXPRESS", "8000", "HUF");
        DhlInvoiceShipmentLine duties = line(shipment, "I1", "Z", "DUTIES & TAXES", "5000", "HUF");
        duties.addCharge(new DhlInvoiceCharge(duties, 1, "DD", "DUTY TAX PAID", new BigDecimal("2000"), null, null, null, new BigDecimal("2000")));
        DhlInvoiceShipmentLine credit = line(shipment, "C1", "Z", "DUTIES & TAXES", "-2000", "HUF");
        credit.addCharge(new DhlInvoiceCharge(credit, 1, "DD", "DUTY TAX PAID REVERSAL", new BigDecimal("-2000"), null, null, null, new BigDecimal("-2000")));
        var value = service.calculate(shipment, List.of(freight, duties, credit), null);
        assertEquals(new BigDecimal("0.00"), value.dutyTaxPaidCost());
        assertEquals(new BigDecimal("0.00"), value.dutyTaxPaidMarkup());
    }

    @Test
    void multiplePositiveDdChargesAndPercentagePricingRequireReview() {
        Shipment shipment = shipment("PERCENTAGE", "10", true);
        DhlInvoiceShipmentLine freight = line(shipment, "R1", "P", "EXPRESS", "8000", "HUF");
        DhlInvoiceShipmentLine duties = line(shipment, "I1", "Z", "DUTIES & TAXES", "5000", "HUF");
        duties.addCharge(new DhlInvoiceCharge(duties, 1, "DD", "DUTY TAX PAID", new BigDecimal("2000"), null, null, null, new BigDecimal("2000")));
        duties.addCharge(new DhlInvoiceCharge(duties, 2, "DD", "DUTY TAX PAID", new BigDecimal("500"), null, null, null, new BigDecimal("500")));
        var value = service.calculate(shipment, List.of(freight, duties), null);
        assertEquals("REVIEW_REQUIRED", value.reconciliationStatus());
        assertNull(value.finalCustomerPrice());
        assertTrue(value.blockers().stream().anyMatch(x -> x.contains("Több különálló")));
        assertTrue(value.blockers().stream().anyMatch(x -> x.contains("százalékos")));
    }

    @Test
    void currenciesAreKeptSeparateAndNeverSummed() {
        Shipment shipment = shipment("FIXED", "1000", false);
        var value = service.calculate(shipment, List.of(
                line(shipment, "R1", "P", "EXPRESS", "8000", "HUF"),
                line(shipment, "R2", "P", "EXPRESS", "20", "EUR")), null);
        assertEquals("REVIEW_REQUIRED", value.reconciliationStatus());
        assertNull(value.actualDhlTotal());
        assertEquals(new BigDecimal("8000"), value.totalsByCurrency().get("HUF"));
        assertEquals(new BigDecimal("20"), value.totalsByCurrency().get("EUR"));
    }

    @Test
    void equalValueLaterInvoiceStillFlagsFinalizedShipmentWithoutChangingSnapshot() {
        Shipment shipment = shipment("FIXED", "1000", false);
        shipment.complete("123", "dhl", List.of("piece"), new BigDecimal("8000"), "HUF");
        DhlInvoiceShipmentLine freight = line(shipment, "R1", "P", "EXPRESS", "8000", "HUF");
        var initial = service.calculate(shipment, List.of(freight), null);
        ShipmentBillingSnapshot snapshot = new ShipmentBillingSnapshot(shipment, initial, UUID.randomUUID());
        DhlInvoiceShipmentLine zeroAdjustment = line(shipment, "ADJ1", "P", "EXPRESS ADJUSTMENT", "0", "HUF");

        var current = service.calculate(shipment, List.of(freight, zeroAdjustment), snapshot);

        assertTrue(current.lateAdjustment());
        assertEquals("REVIEW_REQUIRED", current.reconciliationStatus());
        assertEquals(new BigDecimal("9000.00"), current.finalizedCustomerPrice());
        assertNull(current.finalCustomerPrice());
    }

    @Test
    void unfinalizedShipmentCannotBeMarkedInvoiced() {
        var shipmentRepository = mock(hu.boltseged.shipment.ShipmentRepository.class);
        var lineRepository = mock(DhlInvoiceShipmentLineRepository.class);
        var snapshotRepository = mock(ShipmentBillingSnapshotRepository.class);
        var accountRepository = mock(hu.boltseged.account.AccountRepository.class);
        BillingReconciliationService guarded = new BillingReconciliationService(shipmentRepository,accountRepository,lineRepository,
                snapshotRepository,new ObjectMapper(),new BigDecimal("1000"));
        Shipment shipment = shipment("FIXED","1000",false);
        shipment.complete("123","dhl",List.of("piece"),new BigDecimal("8000"),"HUF");
        when(shipmentRepository.findAllById(anyCollection())).thenReturn(List.of(shipment));
        when(accountRepository.findAllByIdForBillingUpdate(anyCollection())).thenReturn(List.of(shipment.getAccount()));
        when(snapshotRepository.findByShipmentIdIn(anyCollection())).thenReturn(List.of());

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> guarded.markInvoiced(List.of(shipment.getId()), new Account("Admin","admin@example.com","hash","ADMIN")));
        assertEquals("UNBILLED",shipment.getBillingStatus());
    }

    @Test
    void staleGrossSnapshotCannotBeMarkedInvoiced() {
        var shipmentRepository = mock(hu.boltseged.shipment.ShipmentRepository.class);
        var lineRepository = mock(DhlInvoiceShipmentLineRepository.class);
        var snapshotRepository = mock(ShipmentBillingSnapshotRepository.class);
        var accountRepository = mock(hu.boltseged.account.AccountRepository.class);
        BillingReconciliationService guarded = new BillingReconciliationService(shipmentRepository, accountRepository,
                lineRepository, snapshotRepository, new ObjectMapper(), new BigDecimal("1000"));
        Shipment shipment = shipment("FIXED", "1000", false);
        shipment.complete("123", "dhl", List.of("piece"), new BigDecimal("8000"), "HUF");
        ShipmentBillingSnapshot stale = mock(ShipmentBillingSnapshot.class);
        when(stale.getShipment()).thenReturn(shipment);
        when(stale.usesNetPricingBasis()).thenReturn(false);
        when(shipmentRepository.findAllById(anyCollection())).thenReturn(List.of(shipment));
        when(accountRepository.findAllByIdForBillingUpdate(anyCollection())).thenReturn(List.of(shipment.getAccount()));
        when(snapshotRepository.findByShipmentIdIn(anyCollection())).thenReturn(List.of(stale));

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> guarded.markInvoiced(List.of(shipment.getId()), new Account("Admin", "admin@example.com", "hash", "ADMIN")));
        assertEquals("UNBILLED", shipment.getBillingStatus());
        verifyNoInteractions(lineRepository);
    }

    @Test
    void rerunMatchingLinksPreviouslyUnmatchedTracking() {
        var shipmentRepository = mock(hu.boltseged.shipment.ShipmentRepository.class);
        var lineRepository = mock(DhlInvoiceShipmentLineRepository.class);
        var snapshotRepository = mock(ShipmentBillingSnapshotRepository.class);
        BillingReconciliationService matching = new BillingReconciliationService(shipmentRepository,null,lineRepository,
                snapshotRepository,new ObjectMapper(),new BigDecimal("1000"));
        Shipment shipment = shipment("FIXED","1000",false);
        DhlInvoiceShipmentLine unmatched = new DhlInvoiceShipmentLine(
                new DhlInvoiceImport("I1",null,"I1","I1","INVOICE",LocalDate.now(),LocalDate.now(),"HUF","A","a.csv","a".repeat(64),null,null,null,null),
                null,"123",LocalDate.now(),"P","EXPRESS",1,"HUF",BigDecimal.TEN,BigDecimal.TEN,
                BigDecimal.ZERO,null,null,"FREIGHT","UNMATCHED","row","{}");
        when(lineRepository.findRematchCandidates()).thenReturn(List.of(unmatched));
        when(shipmentRepository.findAllByMasterTrackingNumber("123")).thenReturn(List.of(shipment));

        var result = matching.rematch();

        assertEquals(1,result.matched());
        assertSame(shipment,unmatched.getShipment());
        assertEquals("MATCHED",unmatched.getMatchingStatus());
    }

    private static Shipment shipment(String pricingType, String pricingValue, boolean customs) {
        Account account = new Account("A", "a@example.com", "hash", "CUSTOMER");
        account.update("A", null, null, null, "a@example.com", pricingType, new BigDecimal(pricingValue));
        Shipment shipment = new Shipment(account, "key", "P", LocalDate.now(), "{}", "{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)));
        shipment.setCustoms("{\"customsDeclarable\":" + customs + "}");
        return shipment;
    }
    private static DhlInvoiceShipmentLine line(Shipment shipment, String invoiceNumber, String productCode,
                                               String productName, String amount, String currency) {
        DhlInvoiceImport invoice = new DhlInvoiceImport(invoiceNumber, null, invoiceNumber, invoiceNumber,
                "INVOICE", LocalDate.now(), LocalDate.now(), currency, "A", invoiceNumber + ".csv",
                String.format("%064d", Math.abs(invoiceNumber.hashCode())), null, null, null, null);
        BigDecimal value = new BigDecimal(amount);
        return new DhlInvoiceShipmentLine(invoice, shipment, "123", LocalDate.now(), productCode, productName, 1,
                currency, value, value, BigDecimal.ZERO, null, null,
                DhlInvoiceCsvParser.classify(productCode, productName), "MATCHED", invoiceNumber, "{}");
    }
}
