package hu.boltseged.billing;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "billingo_settings")
public class BillingoSettings {
    @Id private Short id;
    private boolean enabled;
    private Long documentBlockId;
    private Long bankAccountId;
    private String paymentMethod;
    private int paymentDeadlineDays;
    private String language;
    private boolean automaticEmail;
    private String unitPriceType;
    private String freightVatCode;
    private BigDecimal freightVatPercent;
    private String customsDutyVatCode;
    private BigDecimal customsDutyVatPercent;
    private String importVatVatCode;
    private BigDecimal importVatVatPercent;
    private String ddHandlingVatCode;
    private BigDecimal ddHandlingVatPercent;
    private String otherVatCode;
    private BigDecimal otherVatPercent;
    private Instant updatedAt;

    protected BillingoSettings() {}

    public void update(boolean enabled, Long documentBlockId, Long bankAccountId, String paymentMethod,
                       int paymentDeadlineDays, String language, boolean automaticEmail, String unitPriceType,
                       Tax freight, Tax customsDuty, Tax importVat, Tax ddHandling, Tax other) {
        this.enabled = enabled;
        this.documentBlockId = documentBlockId;
        this.bankAccountId = bankAccountId;
        this.paymentMethod = paymentMethod;
        this.paymentDeadlineDays = paymentDeadlineDays;
        this.language = language;
        this.automaticEmail = automaticEmail;
        this.unitPriceType = "net";
        freightVatCode = freight.code(); freightVatPercent = freight.percent();
        customsDutyVatCode = customsDuty.code(); customsDutyVatPercent = customsDuty.percent();
        importVatVatCode = importVat.code(); importVatVatPercent = importVat.percent();
        ddHandlingVatCode = ddHandling.code(); ddHandlingVatPercent = ddHandling.percent();
        otherVatCode = other.code(); otherVatPercent = other.percent();
        updatedAt = Instant.now();
    }

    public boolean isEnabled() { return enabled; }
    public Long getDocumentBlockId() { return documentBlockId; }
    public Long getBankAccountId() { return bankAccountId; }
    public String getPaymentMethod() { return paymentMethod; }
    public int getPaymentDeadlineDays() { return paymentDeadlineDays; }
    public String getLanguage() { return language; }
    public boolean isAutomaticEmail() { return automaticEmail; }
    public String getUnitPriceType() { return "net"; }
    public Tax freightTax() { return new Tax(freightVatCode, freightVatPercent); }
    public Tax customsDutyTax() { return new Tax(customsDutyVatCode, customsDutyVatPercent); }
    public Tax importVatTax() { return new Tax(importVatVatCode, importVatVatPercent); }
    public Tax ddHandlingTax() { return new Tax(ddHandlingVatCode, ddHandlingVatPercent); }
    public Tax otherTax() { return new Tax(otherVatCode, otherVatPercent); }
    public record Tax(String code, BigDecimal percent) {}
}
