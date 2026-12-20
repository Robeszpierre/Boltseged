package hu.boltseged.billing;

import hu.boltseged.billing.reconciliation.DhlInvoiceCharge;
import hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine;

import java.math.BigDecimal;
import java.util.*;

final class DhlCustomsChargeClassifier {
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private DhlCustomsChargeClassifier() {}

    static Result classify(DhlInvoiceShipmentLine line) {
        BigDecimal duty = ZERO, regulatory = ZERO, importVat = ZERO, dd = ZERO,
                personalizedClearance = ZERO, customsWarehousing = ZERO;
        Set<String> unknown = new LinkedHashSet<>();
        for (DhlInvoiceCharge charge : line.getCharges()) {
            BigDecimal amount = net(charge);
            if (amount.signum() == 0) continue;
            String code = Optional.ofNullable(charge.getCode()).orElse("").trim().toUpperCase(Locale.ROOT);
            switch (code) {
                case "XX" -> duty = duty.add(amount);
                case "XK" -> regulatory = regulatory.add(amount);
                case "XB" -> importVat = importVat.add(amount);
                case "DD" -> dd = dd.add(amount);
                case "WJ" -> personalizedClearance = personalizedClearance.add(amount);
                case "WK" -> customsWarehousing = customsWarehousing.add(amount);
                default -> unknown.add(code.isBlank() ? "(hiányzó kód)" : code);
            }
        }
        BigDecimal known = duty.add(regulatory).add(importVat).add(dd)
                .add(personalizedClearance).add(customsWarehousing);
        BigDecimal lineNet = Optional.ofNullable(line.getAmountExclVat()).orElse(ZERO);
        return new Result(duty, regulatory, importVat, dd, personalizedClearance, customsWarehousing, known, lineNet,
                List.copyOf(unknown));
    }

    private static BigDecimal net(DhlInvoiceCharge charge) {
        return Optional.ofNullable(charge.getCharge()).orElse(ZERO)
                .subtract(Optional.ofNullable(charge.getDiscount()).orElse(ZERO));
    }

    record Result(BigDecimal customsDuty, BigDecimal regulatoryFees, BigDecimal importVat,
                  BigDecimal ddHandling, BigDecimal personalizedClearance, BigDecimal customsWarehousing,
                  BigDecimal knownTotal, BigDecimal lineNet,
                  List<String> unknownCodes) {
        boolean reconciles() { return unknownCodes.isEmpty() && knownTotal.compareTo(lineNet) == 0; }
    }
}
