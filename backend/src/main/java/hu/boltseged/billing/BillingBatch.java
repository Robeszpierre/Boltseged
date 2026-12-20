package hu.boltseged.billing;

import hu.boltseged.account.Account;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.*;
import java.util.*;

@Entity
@Table(name = "billing_batches")
public class BillingBatch {
    @Id private UUID id;
    private String status;
    private LocalDate fulfillmentDate;
    private boolean automaticEmail;
    private String fingerprint;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String totalsJson;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String skippedJson;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "created_by") private Account createdBy;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant completedAt;
    @Version private long version;
    @OneToMany(mappedBy = "batch", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<BillingBatchItem> items = new ArrayList<>();

    protected BillingBatch() {}
    public BillingBatch(Account createdBy, LocalDate fulfillmentDate, boolean automaticEmail, String fingerprint,
                        String totalsJson, String skippedJson) {
        id = UUID.randomUUID(); status = "PREVIEW"; this.createdBy = createdBy;
        this.fulfillmentDate = fulfillmentDate; this.automaticEmail = automaticEmail; this.fingerprint = fingerprint;
        this.totalsJson = totalsJson; this.skippedJson = skippedJson; createdAt = Instant.now(); updatedAt = createdAt;
    }
    public void add(BillingBatchItem item) { items.add(item); }
    public void queue() { status = "QUEUED"; updatedAt = Instant.now(); }
    public void running() { status = "RUNNING"; updatedAt = Instant.now(); }
    public void finish(String value) { status = value; completedAt = Instant.now(); updatedAt = completedAt; }
    public UUID getId() { return id; }
    public String getStatus() { return status; }
    public LocalDate getFulfillmentDate() { return fulfillmentDate; }
    public boolean isAutomaticEmail() { return automaticEmail; }
    public String getFingerprint() { return fingerprint; }
    public String getTotalsJson() { return totalsJson; }
    public String getSkippedJson() { return skippedJson; }
    public List<BillingBatchItem> getItems() { return items; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Account getCreatedBy() { return createdBy; }
}
