package hu.boltseged.admin;

import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.BillingReconciliationService;
import hu.boltseged.billing.IncrementalBillingService;
import hu.boltseged.billing.IssuedBillingTotalsService;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.*;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AdminBillingCurrencyTest {
    @Test
    void reviewRequiredIncrementalFilterRunsBeforePagination() {
        ShipmentRepository repo = mock(ShipmentRepository.class);
        BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        IssuedBillingTotalsService issued = mock(IssuedBillingTotalsService.class);
        List<Shipment> all = new ArrayList<>();
        Map<UUID, BillingReconciliationService.Calculation> calculations = new HashMap<>();
        Map<UUID, IncrementalBillingService.Selection> selections = new HashMap<>();
        for (int index = 0; index < 30; index++) {
            Shipment shipment = shipment("HUF", "1", "1");
            all.add(shipment);
            calculations.put(shipment.getId(), calculation(shipment, "HUF", "1", "1", true));
            String state = index % 3 == 0 ? "REVIEW_REQUIRED" : "UNBILLED";
            selections.put(shipment.getId(), selection(shipment, "1", "0", "0", "1", state));
        }
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Sort.class))).thenReturn(all);
        when(reconciliation.calculateAll(all)).thenReturn(calculations);
        when(incremental.selectAll(all)).thenReturn(selections);
        when(issued.totals(all)).thenReturn(Map.of());
        AdminBillingController controller = new AdminBillingController(repo, reconciliation, incremental, issued);

        Page<AdminBillingController.Row> result = controller.list(null, null, null, null, null, null,
                null, "REVIEW_REQUIRED", "BILLABLE", PageRequest.of(1, 5));

        assertEquals(10, result.getTotalElements());
        assertEquals(5, result.getContent().size());
        assertTrue(result.getContent().stream().allMatch(row -> "REVIEW_REQUIRED".equals(row.billingProgressStatus())));
        verify(repo, never()).findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Pageable.class));
    }

    @Test
    void csvUsesPersistedCurrencyAndFinalActualCustomerPrice() {
        ShipmentRepository repo = mock(ShipmentRepository.class);
        BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        Shipment huf = shipment("HUF", "8470", "9470");
        var calculation = calculation(huf, "HUF", "8353", "9353", true);
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Sort.class))).thenReturn(List.of(huf));
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(huf)));
        when(reconciliation.calculateAll(anyCollection())).thenReturn(Map.of(huf.getId(), calculation));
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        when(incremental.selectAll(anyCollection())).thenReturn(Map.of(huf.getId(), selection(huf)));
        IssuedBillingTotalsService issued = mock(IssuedBillingTotalsService.class);
        when(issued.totals(anyCollection())).thenReturn(Map.of());
        AdminBillingController controller = new AdminBillingController(repo, reconciliation, incremental, issued);

        String csv = new String(controller.csv(null,null,null,null,null,null,null,"BILLABLE").getBody(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.contains("\"9353\""));
        assertTrue(csv.contains("\"HUF\""));
        assertFalse(csv.contains("\"EUR\""));
        assertEquals("HUF", controller.list(null,null,null,null,null,null,null,null,"BILLABLE",Pageable.unpaged()).getContent().getFirst().currency());
    }

    @Test
    void summaryKeepsCurrenciesSeparateAndUsesIncrementalBillableAmounts() {
        ShipmentRepository repo = mock(ShipmentRepository.class);
        BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        Shipment huf = shipment("HUF", "8470", "9470");
        Shipment eur = shipment("EUR", "50", "60");
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Sort.class))).thenReturn(List.of(huf, eur));
        when(reconciliation.calculateAll(anyCollection())).thenReturn(Map.of(
                huf.getId(), calculation(huf,"HUF","8353","9353",true),
                eur.getId(), calculation(eur,"EUR","50",null,false)));
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        when(incremental.selectAll(anyCollection())).thenReturn(Map.of(
                huf.getId(), selection(huf, "8353", "1000", "0", "9353", "UNBILLED"),
                eur.getId(), selection(eur, "0", "0", "0", "0", "WAITING_FOR_DHL_COST")));
        IssuedBillingTotalsService issued = mock(IssuedBillingTotalsService.class);
        when(issued.totals(anyCollection())).thenReturn(Map.of(huf.getId(), new IssuedBillingTotalsService.Totals(
                "HUF", new BigDecimal("54852"), new BigDecimal("60852"), new BigDecimal("4000"),
                new BigDecimal("2000"), new BigDecimal("6000"), false)));
        List<BillingSummaryController.Summary> summary = new BillingSummaryController(repo,reconciliation,incremental,issued).summary(null,null,null,null,null,"BILLABLE");
        assertEquals(2, summary.size());
        var hufSummary = summary.stream().filter(x->x.currency().equals("HUF")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("9353"), hufSummary.billableCustomerAmount());
        assertEquals(new BigDecimal("54852"), hufSummary.billedDhlNetCost());
        assertEquals(new BigDecimal("60852"), hufSummary.billedCustomerNet());
        assertEquals(new BigDecimal("4000"), hufSummary.billedFreightMarkup());
        assertEquals(new BigDecimal("2000"), hufSummary.billedDdMarkup());
        assertEquals(new BigDecimal("6000"), hufSummary.billedNetMargin());
        assertEquals(new BigDecimal("8353"), hufSummary.pendingDhlNetCost());
        assertEquals(new BigDecimal("9353"), hufSummary.pendingCustomerNet());
        assertEquals(BigDecimal.ZERO, summary.stream().filter(x->x.currency().equals("EUR")).findFirst().orElseThrow().billableCustomerAmount());
    }

    @Test
    void summaryReportsIssuedRegressionTotalsWithNoPendingAmounts() {
        ShipmentRepository repo = mock(ShipmentRepository.class);
        BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        IncrementalBillingService incremental = mock(IncrementalBillingService.class);
        IssuedBillingTotalsService issued = mock(IssuedBillingTotalsService.class);
        List<Shipment> source = List.of(shipment("HUF", "1", "1"), shipment("HUF", "2", "2"),
                shipment("HUF", "3", "3"), shipment("HUF", "4", "4"));
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Sort.class))).thenReturn(source);
        Map<UUID, BillingReconciliationService.Calculation> calculations = new HashMap<>();
        Map<UUID, IncrementalBillingService.Selection> selections = new HashMap<>();
        source.forEach(shipment -> {
            calculations.put(shipment.getId(), calculation(shipment, "HUF", "1", "1", true));
            selections.put(shipment.getId(), selection(shipment));
        });
        when(reconciliation.calculateAll(anyCollection())).thenReturn(calculations);
        when(incremental.selectAll(anyCollection())).thenReturn(selections);
        when(issued.totals(anyCollection())).thenReturn(Map.of(source.getFirst().getId(),
                new IssuedBillingTotalsService.Totals("HUF", new BigDecimal("54852"),
                        new BigDecimal("60852"), new BigDecimal("4000"), new BigDecimal("2000"),
                        new BigDecimal("6000"), false)));

        var total = new BillingSummaryController(repo, reconciliation, incremental, issued)
                .summary(null, null, null, null, null, "BILLABLE").getFirst();

        assertEquals(new BigDecimal("54852"), total.billedDhlNetCost());
        assertEquals(new BigDecimal("60852"), total.billedCustomerNet());
        assertEquals(new BigDecimal("6000"), total.billedNetMargin());
        assertEquals(BigDecimal.ZERO, total.pendingDhlNetCost());
        assertEquals(BigDecimal.ZERO, total.pendingCustomerNet());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void defaultBillingSpecificationExcludesOwnCompanyAccounts() {
        Root<Shipment> root = mock(Root.class);
        Path account = mock(Path.class);
        Path<Boolean> excluded = mock(Path.class);
        CriteriaBuilder criteria = mock(CriteriaBuilder.class);
        Predicate predicate = mock(Predicate.class);
        when(root.get("account")).thenReturn(account);
        when(account.get("customerBillingExcluded")).thenReturn((Path) excluded);
        when(criteria.isFalse(excluded)).thenReturn(predicate);
        when(criteria.and(any(Predicate[].class))).thenReturn(predicate);

        AdminBillingController.spec(null, null, null, null, null, null, "BILLABLE")
                .toPredicate(root, null, criteria);

        verify(criteria).isFalse(excluded);
    }

    @Test
    void ownCompanySummaryKeepsActualDhlCostsWithoutCustomerBilling() {
        ShipmentRepository repo = mock(ShipmentRepository.class);
        BillingReconciliationService reconciliation = mock(BillingReconciliationService.class);
        Shipment own = shipment("HUF", "8470", "9470");
        own.getAccount().setCustomerBillingExcluded(true);
        var value = calculation(own, "HUF", "8353", null, false);
        when(repo.findAll(any(org.springframework.data.jpa.domain.Specification.class), any(Sort.class))).thenReturn(List.of(own));
        when(reconciliation.calculateAll(anyCollection())).thenReturn(Map.of(own.getId(), value));

        var result = new BillingSummaryController(repo, reconciliation, mock(IncrementalBillingService.class),
                mock(IssuedBillingTotalsService.class))
                .excludedSummary(null, null, null, null, null);

        assertEquals(1, result.getFirst().shipmentCount());
        assertEquals(new BigDecimal("8353"), result.getFirst().actualDhlTotal());
    }

    private static Shipment shipment(String currency, String cost, String price) {
        Account account = new Account("A", "a-" + currency + "@example.com", "hash", "CUSTOMER");
        Shipment shipment = new Shipment(account, "key-" + currency, "P", LocalDate.of(2026,1,1), "{}", "{}",
                List.of(new Shipment.PackageInput(BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ONE)));
        shipment.price(new BigDecimal(cost),new BigDecimal(price));
        shipment.complete("tracking-" + currency,"dhl",List.of("piece"),new BigDecimal(cost),currency);
        return shipment;
    }
    private static IncrementalBillingService.Selection selection(Shipment shipment) {
        return selection(shipment, "0", "0", "0", "0", "ALL_RECEIVED_BILLED");
    }
    private static IncrementalBillingService.Selection selection(Shipment shipment, String dhlNet,
                                                                  String freightMarkup, String ddMarkup,
                                                                  String customerNet, String state) {
        List<hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine> lines = new BigDecimal(dhlNet).signum() > 0
                ? List.of(mock(hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine.class)) : List.of();
        return new IncrementalBillingService.Selection(shipment, shipment.getCurrency(), lines, List.of(),
                new hu.boltseged.billing.CustomerBillingBreakdownService.Parameters(
                        shipment.getMasterTrackingNumber(), shipment.getShipDate(), "HU", "1051", "P", null,
                        shipment.getPackages().size(), List.of(), null, null, null, List.of()),
                new BigDecimal(dhlNet), new BigDecimal(freightMarkup), new BigDecimal(ddMarkup),
                new BigDecimal(customerNet), new BigDecimal(freightMarkup).signum() > 0,
                new BigDecimal(ddMarkup).signum() > 0, state, List.of());
    }
    private static BillingReconciliationService.Calculation calculation(Shipment shipment, String currency,
                                                                         String actual, String finalPrice,
                                                                         boolean finalized) {
        BigDecimal value = new BigDecimal(actual);
        BigDecimal customer = finalPrice == null ? null : new BigDecimal(finalPrice);
        BillingReconciliationService.SnapshotView snapshot = finalized ? new BillingReconciliationService.SnapshotView(
                currency,value,BigDecimal.ZERO,BigDecimal.ZERO,value,value,BigDecimal.ZERO,new BigDecimal("1000"),
                BigDecimal.ZERO,BigDecimal.ZERO,customer,customer.subtract(value),"NET_V2",null,null) : null;
        return new BillingReconciliationService.Calculation(shipment.getId(), currency, Map.of(currency,value),
                value,BigDecimal.ZERO,BigDecimal.ZERO,value,value,BigDecimal.ZERO,"FIXED",new BigDecimal("1000"),
                shipment.getAccount().isCustomerBillingExcluded(),
                new BigDecimal("1000"),BigDecimal.ZERO,BigDecimal.ZERO,customer,
                customer == null ? null : customer.subtract(value),"RECONCILED",finalized,false,
                finalized ? value : null,finalized ? customer : null,null,null,snapshot,List.of(),List.of("INV-1"));
    }
}
