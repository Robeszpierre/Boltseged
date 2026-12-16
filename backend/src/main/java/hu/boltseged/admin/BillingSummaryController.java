package hu.boltseged.admin;

import hu.boltseged.billing.*;
import hu.boltseged.billing.reconciliation.BillingReconciliationService;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/admin/billing")
public class BillingSummaryController {
    private final ShipmentRepository shipments;
    private final BillingReconciliationService reconciliation;
    private final IncrementalBillingService incrementalBilling;
    private final IssuedBillingTotalsService issuedTotals;
    public BillingSummaryController(ShipmentRepository shipments, BillingReconciliationService reconciliation,
                                    IncrementalBillingService incrementalBilling,
                                    IssuedBillingTotalsService issuedTotals) {
        this.shipments = shipments; this.reconciliation = reconciliation; this.incrementalBilling = incrementalBilling;
        this.issuedTotals = issuedTotals;
    }

    @GetMapping("/summary")
    @Transactional(readOnly = true)
    List<Summary> summary(@RequestParam(required = false) UUID accountId,
                          @RequestParam(required = false) String billingStatus,
                          @RequestParam(required = false) LocalDate from,
                          @RequestParam(required = false) LocalDate to,
                          @RequestParam(required = false) String reconciliationStatus,
                          @RequestParam(defaultValue = "BILLABLE") String billingEligibility) {
        List<Shipment> source = shipments.findAll(AdminBillingController.spec(accountId, billingStatus, null, null, from, to, billingEligibility), Sort.unsorted());
        Map<UUID, BillingReconciliationService.Calculation> calculations = reconciliation.calculateAll(source);
        Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAll(source);
        Map<String, MutableSummary> grouped = new TreeMap<>();
        for (Shipment shipment : source) {
            var value = calculations.get(shipment.getId());
            if (reconciliationStatus != null && !reconciliationStatus.isBlank() && !reconciliationStatus.equals(value.reconciliationStatus())) continue;
            var selection = selections.get(shipment.getId());
            String currency = selection == null ? shipment.getCurrency() : selection.currency();
            MutableSummary sum = grouped.computeIfAbsent(currency, ignored -> new MutableSummary(currency));
            sum.add(shipment, value, selection);
        }
        issuedTotals.totals(source).forEach((shipmentId, totals) ->
                grouped.computeIfAbsent(totals.currency(), MutableSummary::new).addIssued(totals));
        return grouped.values().stream().map(MutableSummary::view).toList();
    }

    @GetMapping("/summary/excluded")
    List<OwnCompanyCostSummary> excludedSummary(@RequestParam(required = false) UUID accountId,
                                                 @RequestParam(required = false) String billingStatus,
                                                 @RequestParam(required = false) LocalDate from,
                                                 @RequestParam(required = false) LocalDate to,
                                                 @RequestParam(required = false) String reconciliationStatus) {
        List<Shipment> source = shipments.findAll(AdminBillingController.spec(
                accountId, billingStatus, null, null, from, to, "EXCLUDED_ACCOUNT"), Sort.unsorted());
        Map<UUID, BillingReconciliationService.Calculation> calculations = reconciliation.calculateAll(source);
        Map<String, MutableOwnCost> grouped = new TreeMap<>();
        for (Shipment shipment : source) {
            var value = calculations.get(shipment.getId());
            if (reconciliationStatus != null && !reconciliationStatus.isBlank()
                    && !reconciliationStatus.equals(value.reconciliationStatus())) continue;
            String currency = value.currency() != null ? value.currency() : shipment.getCurrency();
            grouped.computeIfAbsent(currency, MutableOwnCost::new).add(value);
        }
        return grouped.values().stream().map(MutableOwnCost::view).toList();
    }

    public record Summary(long shipmentCount, long reconciledCount, long waitingCount,
                          BigDecimal quotedDhlCost, BigDecimal actualFreightCost,
                          BigDecimal actualDutiesTaxesCost, BigDecimal actualOtherCost,
                          BigDecimal dhlNetAmount, BigDecimal dhlTaxAmount, BigDecimal actualDhlTotal,
                          BigDecimal shipmentMargin,
                          BigDecimal ddMargin, BigDecimal totalMargin,
                          BigDecimal billableCustomerAmount, String currency,
                          BigDecimal billedDhlNetCost, BigDecimal billedCustomerNet,
                          BigDecimal billedFreightMarkup, BigDecimal billedDdMarkup,
                          BigDecimal billedNetMargin, BigDecimal pendingDhlNetCost,
                          BigDecimal pendingCustomerNet, long historicalReviewCount) {}
    public record OwnCompanyCostSummary(long shipmentCount, BigDecimal actualFreightCost,
                                        BigDecimal actualDutiesTaxesCost, BigDecimal actualOtherCost,
                                        BigDecimal dhlNetAmount, BigDecimal dhlTaxAmount,
                                        BigDecimal actualDhlTotal, String currency) {}
    private static final class MutableSummary {
        long count, reconciled, waiting;
        long historicalReview;
        BigDecimal quoted = BigDecimal.ZERO, freight = BigDecimal.ZERO, duties = BigDecimal.ZERO,
                other = BigDecimal.ZERO, net = BigDecimal.ZERO, tax = BigDecimal.ZERO,
                actual = BigDecimal.ZERO, shipmentMargin = BigDecimal.ZERO,
                ddMargin = BigDecimal.ZERO, margin = BigDecimal.ZERO, billable = BigDecimal.ZERO,
                billedDhl = BigDecimal.ZERO, billedCustomer = BigDecimal.ZERO,
                billedFreightMarkup = BigDecimal.ZERO, billedDdMarkup = BigDecimal.ZERO,
                billedMargin = BigDecimal.ZERO, pendingDhl = BigDecimal.ZERO, pendingCustomer = BigDecimal.ZERO;
        final String currency;
        MutableSummary(String currency) { this.currency = currency; }
        void add(Shipment shipment, BillingReconciliationService.Calculation value,
                 IncrementalBillingService.Selection selection) {
            count++;
            quoted = add(quoted, shipment.getDhlEstimatedCost());
            freight = add(freight, value.actualFreightCost()); duties = add(duties, value.actualDutiesTaxesCost());
            other = add(other, value.actualOtherCost()); actual = add(actual, value.actualDhlTotal());
            tax = add(tax, value.dhlTaxAmount());
            if (selection == null) return;
            net = add(net, selection.dhlNetCost());
            if ("ALL_RECEIVED_BILLED".equals(selection.state())) reconciled++;
            if ("WAITING_FOR_DHL_COST".equals(selection.state())) waiting++;
            shipmentMargin = add(shipmentMargin, selection.freightMarkup());
            ddMargin = add(ddMargin, selection.ddMarkup());
            margin = margin.add(selection.freightMarkup()).add(selection.ddMarkup());
            if (selection.billable()) {
                billable = billable.add(selection.netTotal());
                pendingDhl = add(pendingDhl, selection.dhlNetCost());
                pendingCustomer = add(pendingCustomer, selection.netTotal());
            }
        }
        void addIssued(IssuedBillingTotalsService.Totals totals) {
            billedDhl = add(billedDhl, totals.dhlNetCost()); billedCustomer = add(billedCustomer, totals.customerNet());
            billedFreightMarkup = add(billedFreightMarkup, totals.freightMarkup());
            billedDdMarkup = add(billedDdMarkup, totals.ddMarkup());
            billedMargin = add(billedMargin, totals.netMargin());
            if (totals.reviewRequired()) historicalReview++;
        }
        Summary view() { return new Summary(count, reconciled, waiting, quoted, freight, duties, other, net, tax, actual,
                shipmentMargin, ddMargin, margin, billable, currency, billedDhl, billedCustomer,
                billedFreightMarkup, billedDdMarkup, billedMargin, pendingDhl, pendingCustomer, historicalReview); }
        static BigDecimal add(BigDecimal left, BigDecimal right) { return right == null ? left : left.add(right); }
    }
    private static final class MutableOwnCost {
        long count;
        BigDecimal freight = BigDecimal.ZERO, duties = BigDecimal.ZERO, other = BigDecimal.ZERO,
                net = BigDecimal.ZERO, tax = BigDecimal.ZERO, actual = BigDecimal.ZERO;
        final String currency;
        MutableOwnCost(String currency) { this.currency = currency; }
        void add(BillingReconciliationService.Calculation value) {
            count++;
            freight = MutableSummary.add(freight, value.actualFreightCost());
            duties = MutableSummary.add(duties, value.actualDutiesTaxesCost());
            other = MutableSummary.add(other, value.actualOtherCost());
            net = MutableSummary.add(net, value.dhlNetAmount());
            tax = MutableSummary.add(tax, value.dhlTaxAmount());
            actual = MutableSummary.add(actual, value.actualDhlTotal());
        }
        OwnCompanyCostSummary view() { return new OwnCompanyCostSummary(count, freight, duties, other, net, tax, actual, currency); }
    }
}
