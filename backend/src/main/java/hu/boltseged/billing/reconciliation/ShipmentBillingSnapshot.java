package hu.boltseged.billing.reconciliation;

import hu.boltseged.shipment.Shipment;
import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "shipment_billing_snapshots")
public class ShipmentBillingSnapshot {
    @Id private UUID id;
    @OneToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "shipment_id", unique = true)
    private Shipment shipment;
    private String currency;
    private BigDecimal actualFreightCost;
    private BigDecimal actualDutiesTaxesCost;
    private BigDecimal actualOtherCost;
    private BigDecimal actualDhlTotal;
    private BigDecimal dhlNetAmount;
    private BigDecimal dhlTaxAmount;
    private String pricingType;
    private BigDecimal pricingValue;
    private BigDecimal shipmentMarkup;
    private BigDecimal dutyTaxPaidCost;
    private BigDecimal dutyTaxPaidMarkup;
    private BigDecimal finalCustomerPrice;
    private BigDecimal totalMargin;
    private String pricingBasis;
    @Column(columnDefinition = "text") private String invoiceNumbers;
    private Instant finalizedAt;
    private UUID finalizedBy;
    private Instant billedAt;
    private UUID billedBy;

    protected ShipmentBillingSnapshot() {}

    public ShipmentBillingSnapshot(Shipment shipment, BillingReconciliationService.Calculation value, UUID adminId) {
        id = UUID.randomUUID();
        this.shipment = shipment;
        currency = value.currency();
        actualFreightCost = value.actualFreightCost();
        actualDutiesTaxesCost = value.actualDutiesTaxesCost();
        actualOtherCost = value.actualOtherCost();
        actualDhlTotal = value.actualDhlTotal();
        dhlNetAmount = value.dhlNetAmount();
        dhlTaxAmount = value.dhlTaxAmount();
        pricingType = value.pricingType();
        pricingValue = value.pricingValue();
        shipmentMarkup = value.shipmentMarkup();
        dutyTaxPaidCost = value.dutyTaxPaidCost();
        dutyTaxPaidMarkup = value.dutyTaxPaidMarkup();
        finalCustomerPrice = value.finalCustomerPrice();
        totalMargin = value.totalMargin();
        pricingBasis = "NET_V2";
        invoiceNumbers = String.join(",", value.invoiceNumbers());
        finalizedAt = Instant.now();
        finalizedBy = adminId;
    }

    public void billed(UUID adminId) { billedAt = Instant.now(); billedBy = adminId; }
    public UUID getId() { return id; }
    public Shipment getShipment() { return shipment; }
    public String getCurrency() { return currency; }
    public BigDecimal getActualFreightCost() { return actualFreightCost; }
    public BigDecimal getActualDutiesTaxesCost() { return actualDutiesTaxesCost; }
    public BigDecimal getActualOtherCost() { return actualOtherCost; }
    public BigDecimal getActualDhlTotal() { return actualDhlTotal; }
    public BigDecimal getDhlNetAmount() { return dhlNetAmount; }
    public BigDecimal getDhlTaxAmount() { return dhlTaxAmount; }
    public String getPricingType() { return pricingType; }
    public BigDecimal getPricingValue() { return pricingValue; }
    public BigDecimal getShipmentMarkup() { return shipmentMarkup; }
    public BigDecimal getDutyTaxPaidCost() { return dutyTaxPaidCost; }
    public BigDecimal getDutyTaxPaidMarkup() { return dutyTaxPaidMarkup; }
    public BigDecimal getFinalCustomerPrice() { return finalCustomerPrice; }
    public BigDecimal getTotalMargin() { return totalMargin; }
    public String getPricingBasis() { return pricingBasis; }
    public boolean usesNetPricingBasis() { return "NET_V2".equals(pricingBasis); }
    public String getInvoiceNumbers() { return invoiceNumbers; }
    public Instant getFinalizedAt() { return finalizedAt; }
    public Instant getBilledAt() { return billedAt; }
}
