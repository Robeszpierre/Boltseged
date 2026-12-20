package hu.boltseged.admin;

import hu.boltseged.account.Account;
import hu.boltseged.billing.reconciliation.BillingReconciliationService;
import hu.boltseged.billing.IncrementalBillingService;
import hu.boltseged.billing.IssuedBillingTotalsService;
import hu.boltseged.shipment.Shipment;
import hu.boltseged.shipment.ShipmentRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/admin/billing")
public class AdminBillingController {
    private final ShipmentRepository shipments;
    private final BillingReconciliationService reconciliation;
    private final IncrementalBillingService incrementalBilling;
    private final IssuedBillingTotalsService issuedTotals;

    public AdminBillingController(ShipmentRepository shipments, BillingReconciliationService reconciliation,
                                  IncrementalBillingService incrementalBilling,
                                  IssuedBillingTotalsService issuedTotals) {
        this.shipments = shipments; this.reconciliation = reconciliation; this.incrementalBilling = incrementalBilling;
        this.issuedTotals = issuedTotals;
    }

    @GetMapping
    Page<Row> list(@RequestParam(required = false) UUID accountId,
                   @RequestParam(required = false) String billingStatus,
                   @RequestParam(required = false) String shipmentStatus,
                   @RequestParam(required = false) String tracking,
                   @RequestParam(required = false) LocalDate from,
                   @RequestParam(required = false) LocalDate to,
                   @RequestParam(required = false) String reconciliationStatus,
                   @RequestParam(required = false) String billingProgressStatus,
                   @RequestParam(defaultValue = "BILLABLE") String billingEligibility,
                   Pageable pageable) {
        Specification<Shipment> spec = spec(accountId, billingStatus, shipmentStatus, tracking, from, to, billingEligibility);
        if ((reconciliationStatus == null || reconciliationStatus.isBlank())
                && (billingProgressStatus == null || billingProgressStatus.isBlank())) {
            Page<Shipment> page = shipments.findAll(spec, pageable);
            Map<UUID, BillingReconciliationService.Calculation> calculations = reconciliation.calculateAll(page.getContent());
            Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAll(page.getContent());
            Map<UUID, IssuedBillingTotalsService.Totals> issued = issuedTotals.totals(page.getContent());
            return page.map(shipment -> Row.from(shipment, calculations.get(shipment.getId()), selections.get(shipment.getId()),
                    issued.get(shipment.getId())));
        }
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : Sort.by(Sort.Direction.DESC, "createdAt");
        List<Shipment> all = shipments.findAll(spec, sort);
        Map<UUID, BillingReconciliationService.Calculation> calculations = reconciliation.calculateAll(all);
        Map<UUID, IncrementalBillingService.Selection> selections = incrementalBilling.selectAll(all);
        Map<UUID, IssuedBillingTotalsService.Totals> issued = issuedTotals.totals(all);
        List<Row> filtered = all.stream().map(shipment -> Row.from(shipment, calculations.get(shipment.getId()),
                        selections.get(shipment.getId()), issued.get(shipment.getId())))
                .filter(row -> reconciliationStatus == null || reconciliationStatus.isBlank()
                        || reconciliationStatus.equals(row.reconciliationStatus()))
                .filter(row -> billingProgressStatus == null || billingProgressStatus.isBlank()
                        || billingProgressStatus.equals(row.billingProgressStatus())).toList();
        int start = Math.min((int) pageable.getOffset(), filtered.size());
        int end = Math.min(start + pageable.getPageSize(), filtered.size());
        return new PageImpl<>(filtered.subList(start, end), pageable, filtered.size());
    }

    @GetMapping("/{shipmentId}/reconciliation")
    BillingDetail detail(@PathVariable UUID shipmentId) {
        Shipment shipment = shipments.findDetailedById(shipmentId).orElseThrow();
        BillingReconciliationService.ShipmentDetail detail = reconciliation.detail(shipmentId);
        IncrementalBillingService.Selection selection = incrementalBilling.selectAll(List.of(shipment)).get(shipmentId);
        return new BillingDetail(detail.calculation(), detail.invoiceLines(), IncrementalView.from(selection));
    }

    @PostMapping("/{shipmentId}/finalize")
    BillingReconciliationService.Calculation finalizeBilling(@PathVariable UUID shipmentId) {
        reconciliation.finalizeBilling(shipmentId, current());
        return reconciliation.calculate(shipments.findDetailedById(shipmentId).orElseThrow());
    }

    @GetMapping("/csv")
    ResponseEntity<byte[]> csv(@RequestParam(required = false) UUID accountId,
                               @RequestParam(required = false) String billingStatus,
                               @RequestParam(required = false) String shipmentStatus,
                               @RequestParam(required = false) String tracking,
                               @RequestParam(required = false) LocalDate from,
                               @RequestParam(required = false) LocalDate to,
                               @RequestParam(required = false) String reconciliationStatus,
                               @RequestParam(defaultValue = "BILLABLE") String billingEligibility) {
        List<Shipment> source = shipments.findAll(spec(accountId, billingStatus, shipmentStatus, tracking, from, to, billingEligibility), Sort.by("createdAt"));
        Map<UUID, BillingReconciliationService.Calculation> calculations = reconciliation.calculateAll(source);
        StringBuilder csv = new StringBuilder("shipment_date,company,master_tracking,package_count,billing_currency,estimated_dhl_cost,estimated_customer_price,actual_freight_net,actual_duties_taxes_net,actual_other_net,dhl_gross_amount,dhl_net_amount,dhl_tax_amount,shipment_markup_net,actual_dd_handling_net,dd_handling_markup_net,total_margin_net,final_customer_net,reconciliation_status,billing_status,dhl_invoice_numbers,finalized_at,billed_at\n");
        for (Shipment shipment : source) {
            var value = calculations.get(shipment.getId());
            if (reconciliationStatus != null && !reconciliationStatus.isBlank() && !reconciliationStatus.equals(value.reconciliationStatus())) continue;
            var finalized = value.finalizedSnapshot();
            BigDecimal exportedFinal = finalized == null ? null : finalized.finalCustomerPrice();
            BigDecimal exportedActual = finalized == null ? value.actualDhlTotal() : finalized.actualDhlTotal();
            append(csv, shipment.getShipDate(), shipment.getAccount().getCompanyName(), textTracking(shipment.getMasterTrackingNumber()),
                    shipment.getPackages().size(), finalized == null ? value.currency() : finalized.currency(), shipment.getDhlEstimatedCost(), shipment.getCustomerPrice(),
                    finalized == null ? value.actualFreightCost() : finalized.actualFreightCost(),
                    finalized == null ? value.actualDutiesTaxesCost() : finalized.actualDutiesTaxesCost(),
                    finalized == null ? value.actualOtherCost() : finalized.actualOtherCost(), exportedActual,
                    finalized == null ? value.dhlNetAmount() : finalized.dhlNetAmount(),
                    finalized == null ? value.dhlTaxAmount() : finalized.dhlTaxAmount(),
                    finalized == null ? value.shipmentMarkup() : finalized.shipmentMarkup(),
                    finalized == null ? value.dutyTaxPaidCost() : finalized.dutyTaxPaidCost(),
                    finalized == null ? value.dutyTaxPaidMarkup() : finalized.dutyTaxPaidMarkup(),
                    finalized == null ? value.totalMargin() : finalized.totalMargin(), exportedFinal, value.reconciliationStatus(),
                    shipment.getBillingStatus(), String.join(";", value.invoiceNumbers()), value.finalizedAt(), value.billedAt());
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=billing.csv")
                .body(("\uFEFF" + csv).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/invoice")
    void invoice(@RequestBody List<UUID> ids) {
        throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,
                "A kézi számlázottra állítás az inkrementális elszámolásban nem használható. Készíts Billingo számlát a kijelölt tételekről.");
    }

    static Specification<Shipment> spec(UUID accountId, String billingStatus, String status, String tracking,
                                        LocalDate from, LocalDate to, String billingEligibility) {
        return (root, query, cb) -> {
            List<Predicate> filters = new ArrayList<>();
            if (accountId != null) filters.add(cb.equal(root.get("account").get("id"), accountId));
            if (billingStatus != null && !billingStatus.isBlank()) filters.add(cb.equal(root.get("billingStatus"), billingStatus));
            if (status != null && !status.isBlank()) filters.add(cb.equal(root.get("status"), status));
            if (tracking != null && !tracking.isBlank()) filters.add(cb.like(cb.lower(root.get("masterTrackingNumber")), "%" + tracking.toLowerCase(Locale.ROOT) + "%"));
            if (from != null) filters.add(cb.greaterThanOrEqualTo(root.get("shipDate"), from));
            if (to != null) filters.add(cb.lessThanOrEqualTo(root.get("shipDate"), to));
            if ("BILLABLE".equalsIgnoreCase(billingEligibility))
                filters.add(cb.or(cb.isFalse(root.get("account").get("customerBillingExcluded")),
                        cb.equal(root.get("billingStatus"), "INVOICED")));
            else if ("NON_BILLABLE".equalsIgnoreCase(billingEligibility))
                filters.add(cb.and(cb.isTrue(root.get("account").get("customerBillingExcluded")),
                        cb.notEqual(root.get("billingStatus"), "INVOICED")));
            else if ("EXCLUDED_ACCOUNT".equalsIgnoreCase(billingEligibility))
                filters.add(cb.isTrue(root.get("account").get("customerBillingExcluded")));
            else if (!"ALL".equalsIgnoreCase(billingEligibility))
                throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "Érvénytelen számlázási jogosultság szűrő.");
            return cb.and(filters.toArray(Predicate[]::new));
        };
    }

    private static void append(StringBuilder target, Object... values) {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) target.append(',');
            target.append(csvValue(values[index]));
        }
        target.append('\n');
    }
    private static String csvValue(Object source) {
        if (source == null) return "\"\"";
        String value = String.valueOf(source);
        if (!value.isEmpty() && "=+-@".indexOf(value.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    private static String textTracking(String value) { return value == null ? "" : "'" + value; }
    private static Account current() { return (Account) SecurityContextHolder.getContext().getAuthentication().getPrincipal(); }

    public record Row(UUID id, String company, String masterTrackingNumber, int packageCount,
                      BigDecimal quotedDhlCost, BigDecimal quotedCustomerPrice, String quotedCurrency,
                      BigDecimal actualFreightCost, BigDecimal actualDutiesTaxesCost, BigDecimal actualOtherCost,
                      BigDecimal actualDhlTotal, BigDecimal dhlNetAmount, BigDecimal dhlTaxAmount,
                      BigDecimal shipmentMarkup, BigDecimal dutyTaxPaidCost,
                      BigDecimal dutyTaxPaidMarkup, BigDecimal finalCustomerPrice, BigDecimal historicalFinalCustomerPrice,
                      String currency, String reconciliationStatus, boolean finalized, boolean lateAdjustment,
                      boolean requiresRefinalization, boolean customerBillingExcluded, List<String> blockers,
                      String billingStatus, String status, String billingProgressStatus,
                       BigDecimal unbilledCustomerNet, List<String> incrementalBillingErrors,
                       BigDecimal billedDhlNet, BigDecimal billedCustomerNet,
                       BigDecimal billedFreightMarkup, BigDecimal billedDdMarkup,
                       BigDecimal billedNetMargin, boolean billedHistoryReviewRequired) {
        static Row from(Shipment shipment, BillingReconciliationService.Calculation value,
                        IncrementalBillingService.Selection selection,
                        IssuedBillingTotalsService.Totals issued) {
            return new Row(shipment.getId(), shipment.getAccount().getCompanyName(), shipment.getMasterTrackingNumber(),
                    shipment.getPackages().size(), shipment.getDhlEstimatedCost(), shipment.getCustomerPrice(), shipment.getCurrency(),
                    value.actualFreightCost(), value.actualDutiesTaxesCost(), value.actualOtherCost(), value.actualDhlTotal(),
                    selection == null ? BigDecimal.ZERO : selection.dhlNetCost(),
                    value.finalizedSnapshot() == null ? value.dhlTaxAmount() : value.finalizedSnapshot().dhlTaxAmount(),
                    selection == null ? BigDecimal.ZERO : selection.freightMarkup(),
                    value.finalizedSnapshot() == null ? value.dutyTaxPaidCost() : value.finalizedSnapshot().dutyTaxPaidCost(),
                    selection == null ? BigDecimal.ZERO : selection.ddMarkup(), value.finalCustomerPrice(),
                    value.finalizedCustomerPrice(), value.currency(), value.reconciliationStatus(), value.finalized(),
                    value.lateAdjustment(), value.finalizedSnapshot() != null && !"NET_V2".equals(value.finalizedSnapshot().pricingBasis()),
                    value.customerBillingExcluded(), value.blockers(), shipment.getBillingStatus(), shipment.getStatus(),
                    selection == null ? "UNBILLED" : selection.state(),
                    selection == null ? null : selection.netTotal(),
                     selection == null ? List.of() : selection.errors(),
                     issued == null ? BigDecimal.ZERO : issued.dhlNetCost(),
                     issued == null ? BigDecimal.ZERO : issued.customerNet(),
                     issued == null ? BigDecimal.ZERO : issued.freightMarkup(),
                     issued == null ? BigDecimal.ZERO : issued.ddMarkup(),
                     issued == null ? BigDecimal.ZERO : issued.netMargin(),
                     issued != null && issued.reviewRequired());
        }
    }
    public record BillingDetail(BillingReconciliationService.Calculation calculation,
                                List<BillingReconciliationService.InvoiceLineView> invoiceLines,
                                IncrementalView incremental) {}
    public record IncrementalView(BigDecimal dhlNetCost, BigDecimal freightMarkup, BigDecimal ddMarkup,
                                  BigDecimal customerNet, String state, List<String> errors) {
        static IncrementalView from(IncrementalBillingService.Selection value) {
            return new IncrementalView(value.dhlNetCost(), value.freightMarkup(), value.ddMarkup(), value.netTotal(),
                    value.state(), value.errors());
        }
    }
}
