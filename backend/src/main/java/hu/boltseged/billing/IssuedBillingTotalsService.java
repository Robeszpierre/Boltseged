package hu.boltseged.billing;

import com.fasterxml.jackson.databind.ObjectMapper;
import hu.boltseged.billing.reconciliation.DhlInvoiceCharge;
import hu.boltseged.shipment.Shipment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
public class IssuedBillingTotalsService {
    private final CustomerInvoiceShipmentRepository invoiceShipments;
    private final CustomerInvoiceDhlLineRepository invoiceLines;
    private final ObjectMapper json;

    public IssuedBillingTotalsService(CustomerInvoiceShipmentRepository invoiceShipments,
                                      CustomerInvoiceDhlLineRepository invoiceLines, ObjectMapper json) {
        this.invoiceShipments = invoiceShipments; this.invoiceLines = invoiceLines; this.json = json;
    }

    @Transactional(readOnly = true)
    public Map<UUID, Totals> totals(Collection<Shipment> shipments) {
        if (shipments.isEmpty()) return Map.of();
        List<UUID> shipmentIds = shipments.stream().map(Shipment::getId).toList();
        Map<Key, List<CustomerInvoiceDhlLine>> lines = new HashMap<>();
        invoiceLines.findByShipmentIdIn(shipmentIds).stream()
                .filter(value -> "BILLED".equals(value.getStatus()) && "ISSUED".equals(value.getInvoice().getStatus()))
                .forEach(value -> lines.computeIfAbsent(new Key(value.getInvoice().getId(), value.getShipment().getId()),
                        ignored -> new ArrayList<>()).add(value));
        Map<UUID, MutableTotals> totals = new HashMap<>();
        invoiceShipments.findByShipmentIdIn(shipmentIds).stream()
                .filter(value -> "ISSUED".equals(value.getInvoice().getStatus()))
                .forEach(allocation -> add(allocation, lines.getOrDefault(
                        new Key(allocation.getInvoice().getId(), allocation.getShipment().getId()), List.of()), totals));
        Map<UUID, Totals> result = new HashMap<>();
        totals.forEach((id, value) -> result.put(id, value.view()));
        return Map.copyOf(result);
    }

    private void add(CustomerInvoiceShipment allocation, List<CustomerInvoiceDhlLine> reservedLines,
                     Map<UUID, MutableTotals> totals) {
        MutableTotals total = totals.computeIfAbsent(allocation.getShipment().getId(), ignored ->
                new MutableTotals(allocation.getInvoice().getCurrency()));
        if (reservedLines.isEmpty() || allocation.getAllocationJson() == null) {
            total.reviewRequired = true;
            return;
        }
        try {
            CustomerInvoiceService.CustomerAllocation frozen = json.readValue(
                    allocation.getAllocationJson(), CustomerInvoiceService.CustomerAllocation.class);
            Set<UUID> expected = new HashSet<>(frozen.dhlLineIds());
            Map<UUID, CustomerInvoiceDhlLine> exactById = new LinkedHashMap<>();
            reservedLines.stream().filter(value -> expected.contains(value.getLine().getId()))
                    .forEach(value -> exactById.putIfAbsent(value.getLine().getId(), value));
            if (expected.isEmpty() || !exactById.keySet().equals(expected)) {
                total.reviewRequired = true;
                return;
            }
            List<CustomerInvoiceDhlLine> exact = List.copyOf(exactById.values());
            BigDecimal dhlNet = exact.stream().map(value -> nvl(value.getLine().getAmountExclVat()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal freightDhl = exact.stream().filter(value -> "FREIGHT".equals(value.getLine().getLineClassification()))
                    .map(value -> nvl(value.getLine().getAmountExclVat())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal ddDhl = exact.stream().filter(value -> "DUTIES_TAXES".equals(value.getLine().getLineClassification()))
                    .flatMap(value -> value.getLine().getCharges().stream())
                    .filter(charge -> "DD".equalsIgnoreCase(charge.getCode())).map(IssuedBillingTotalsService::chargeNet)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal freightCustomer = itemTotal(frozen, "FREIGHT");
            BigDecimal ddCustomer = itemTotal(frozen, "DD_HANDLING");
            total.add(dhlNet, frozen.netTotal(), freightCustomer.subtract(freightDhl), ddCustomer.subtract(ddDhl));
        } catch (Exception ignored) {
            // Historical allocations without complete immutable line evidence are intentionally not guessed.
            total.reviewRequired = true;
        }
    }

    private static BigDecimal itemTotal(CustomerInvoiceService.CustomerAllocation allocation, String category) {
        return allocation.items().stream().filter(item -> category.equals(item.category()))
                .map(item -> nvl(item.netAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
    private static BigDecimal chargeNet(DhlInvoiceCharge charge) {
        return nvl(charge.getCharge()).subtract(nvl(charge.getDiscount()));
    }
    private static BigDecimal nvl(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }
    private record Key(UUID invoiceId, UUID shipmentId) {}
    private static final class MutableTotals {
        final String currency;
        BigDecimal dhlNet = BigDecimal.ZERO, customerNet = BigDecimal.ZERO,
                freightMarkup = BigDecimal.ZERO, ddMarkup = BigDecimal.ZERO;
        boolean reviewRequired;
        MutableTotals(String currency) { this.currency = currency; }
        void add(BigDecimal dhl, BigDecimal customer, BigDecimal freight, BigDecimal dd) {
            dhlNet = dhlNet.add(dhl); customerNet = customerNet.add(customer);
            freightMarkup = freightMarkup.add(freight); ddMarkup = ddMarkup.add(dd);
        }
        Totals view() { return new Totals(currency, dhlNet, customerNet, freightMarkup, ddMarkup,
                customerNet.subtract(dhlNet), reviewRequired); }
    }
    public record Totals(String currency, BigDecimal dhlNetCost, BigDecimal customerNet,
                         BigDecimal freightMarkup, BigDecimal ddMarkup, BigDecimal netMargin,
                         boolean reviewRequired) {}
}
