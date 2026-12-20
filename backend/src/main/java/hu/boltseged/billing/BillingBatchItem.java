package hu.boltseged.billing;

import hu.boltseged.account.Account;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "billing_batch_items")
public class BillingBatchItem {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "batch_id") private BillingBatch batch;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "account_id") private Account account;
    private String currency;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String shipmentIds;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String dhlLineIds;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String previewJson;
    private String status;
    private BigDecimal customerNet;
    private BigDecimal dhlNet;
    private BigDecimal netMargin;
    private UUID customerInvoiceId;
    @Column(columnDefinition = "text") private String safeError;
    private Instant createdAt;
    private Instant updatedAt;

    protected BillingBatchItem() {}
    public BillingBatchItem(BillingBatch batch, Account account, String currency, String shipmentIds,
                            String dhlLineIds, String previewJson, BigDecimal customerNet,
                            BigDecimal dhlNet, BigDecimal netMargin) {
        id = UUID.randomUUID(); this.batch = batch; this.account = account; this.currency = currency;
        this.shipmentIds = shipmentIds; this.dhlLineIds = dhlLineIds; this.previewJson = previewJson;
        this.customerNet = customerNet; this.dhlNet = dhlNet; this.netMargin = netMargin;
        status = "PENDING"; createdAt = Instant.now(); updatedAt = createdAt;
    }
    public void running() { status = "RUNNING"; safeError = null; updatedAt = Instant.now(); }
    public void invoice(UUID id) { customerInvoiceId = id; updatedAt = Instant.now(); }
    public void success() { status = "SUCCEEDED"; safeError = null; updatedAt = Instant.now(); }
    public void failed(String error) { status = "FAILED"; safeError = error; updatedAt = Instant.now(); }
    public void review(String error) { status = "REVIEW_REQUIRED"; safeError = error; updatedAt = Instant.now(); }
    public void retry() { status = "RETRY_PENDING"; safeError = null; updatedAt = Instant.now(); }
    public UUID getId() { return id; }
    public BillingBatch getBatch() { return batch; }
    public Account getAccount() { return account; }
    public String getCurrency() { return currency; }
    public String getShipmentIds() { return shipmentIds; }
    public String getDhlLineIds() { return dhlLineIds; }
    public String getPreviewJson() { return previewJson; }
    public String getStatus() { return status; }
    public BigDecimal getCustomerNet() { return customerNet; }
    public BigDecimal getDhlNet() { return dhlNet; }
    public BigDecimal getNetMargin() { return netMargin; }
    public UUID getCustomerInvoiceId() { return customerInvoiceId; }
    public String getSafeError() { return safeError; }
}
