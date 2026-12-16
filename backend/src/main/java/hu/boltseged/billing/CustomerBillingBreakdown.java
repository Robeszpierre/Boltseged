package hu.boltseged.billing;

import hu.boltseged.billing.reconciliation.ShipmentBillingSnapshot;
import hu.boltseged.shipment.Shipment;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "customer_billing_breakdowns")
public class CustomerBillingBreakdown {
    @Id private UUID id;
    @OneToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "snapshot_id", unique = true)
    private ShipmentBillingSnapshot snapshot;
    @OneToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "shipment_id", unique = true)
    private Shipment shipment;
    private String currency;
    private BigDecimal freightAmount;
    private BigDecimal customsDutyAmount;
    private BigDecimal importVatAmount;
    private BigDecimal ddHandlingAmount;
    private BigDecimal otherAmount;
    private BigDecimal totalAmount;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String itemsJson;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String parametersJson;
    private Instant createdAt;

    protected CustomerBillingBreakdown() {}

    public CustomerBillingBreakdown(ShipmentBillingSnapshot snapshot, Shipment shipment, String currency,
                                    BigDecimal freightAmount, BigDecimal customsDutyAmount,
                                    BigDecimal importVatAmount, BigDecimal ddHandlingAmount,
                                    BigDecimal otherAmount, BigDecimal totalAmount,
                                    String itemsJson, String parametersJson) {
        id = UUID.randomUUID(); this.snapshot = snapshot; this.shipment = shipment; this.currency = currency;
        this.freightAmount = freightAmount; this.customsDutyAmount = customsDutyAmount;
        this.importVatAmount = importVatAmount; this.ddHandlingAmount = ddHandlingAmount;
        this.otherAmount = otherAmount; this.totalAmount = totalAmount;
        this.itemsJson = itemsJson; this.parametersJson = parametersJson; createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public ShipmentBillingSnapshot getSnapshot() { return snapshot; }
    public Shipment getShipment() { return shipment; }
    public String getCurrency() { return currency; }
    public BigDecimal getFreightAmount() { return freightAmount; }
    public BigDecimal getCustomsDutyAmount() { return customsDutyAmount; }
    public BigDecimal getImportVatAmount() { return importVatAmount; }
    public BigDecimal getDdHandlingAmount() { return ddHandlingAmount; }
    public BigDecimal getOtherAmount() { return otherAmount; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public String getItemsJson() { return itemsJson; }
    public String getParametersJson() { return parametersJson; }
    public Instant getCreatedAt() { return createdAt; }
}
