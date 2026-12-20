package hu.boltseged.billing;

import hu.boltseged.account.Account;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@Entity
@Table(name = "customer_invoices")
public class CustomerInvoice {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "account_id") private Account account;
    private String currency;
    private String vendorId;
    private String status;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String partnerSnapshot;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String itemsJson;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String settingsJson;
    private BigDecimal netTotal;
    private BigDecimal vatTotal;
    private BigDecimal grossTotal;
    private BigDecimal agreedCustomerTotal;
    @Column(columnDefinition = "text") private String invoiceComment;
    private LocalDate fulfillmentDate;
    private LocalDate dueDate;
    private Long billingoPartnerId;
    private Long billingoDocumentId;
    private String invoiceNumber;
    private LocalDate issueDate;
    private String emailStatus;
    @Column(columnDefinition = "text") private String safeError;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant issuedAt;
    private UUID batchItemId;
    @Version private long version;
    @org.hibernate.annotations.BatchSize(size = 50)
    @OneToMany(mappedBy = "invoice", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<CustomerInvoiceShipment> shipments = new ArrayList<>();

    protected CustomerInvoice() {}

    public CustomerInvoice(Account account, String currency, String vendorId, String partnerSnapshot,
                           String itemsJson, String settingsJson, BigDecimal netTotal, BigDecimal vatTotal, BigDecimal grossTotal,
                           BigDecimal agreedCustomerTotal, LocalDate fulfillmentDate, LocalDate dueDate) {
        this(account, currency, vendorId, partnerSnapshot, itemsJson, settingsJson, netTotal, vatTotal, grossTotal,
                agreedCustomerTotal, null, fulfillmentDate, dueDate);
    }

    public CustomerInvoice(Account account, String currency, String vendorId, String partnerSnapshot,
                           String itemsJson, String settingsJson, BigDecimal netTotal, BigDecimal vatTotal, BigDecimal grossTotal,
                           BigDecimal agreedCustomerTotal, String invoiceComment, LocalDate fulfillmentDate, LocalDate dueDate) {
        id = UUID.randomUUID(); this.account = account; this.currency = currency; this.vendorId = vendorId;
        status = "PREPARED"; this.partnerSnapshot = partnerSnapshot; this.itemsJson = itemsJson;
        this.settingsJson = settingsJson;
        this.netTotal = netTotal; this.vatTotal = vatTotal; this.grossTotal = grossTotal;
        this.agreedCustomerTotal = agreedCustomerTotal; this.invoiceComment = invoiceComment;
        this.fulfillmentDate = fulfillmentDate; this.dueDate = dueDate;
        emailStatus = "NOT_REQUESTED"; createdAt = Instant.now(); updatedAt = createdAt;
    }

    public void addShipment(CustomerInvoiceShipment value) { shipments.add(value); }
    public void attachBatchItem(UUID value) { batchItemId = value; }
    public void dispatching() { status = "DISPATCHING"; safeError = null; updatedAt = Instant.now(); }
    public void issued(long partnerId, long documentId, String number, LocalDate date) {
        billingoPartnerId = partnerId; billingoDocumentId = documentId; invoiceNumber = number; issueDate = date;
        status = "ISSUED"; issuedAt = Instant.now(); safeError = null; updatedAt = issuedAt;
    }
    public void failed(String error) { status = "FAILED"; safeError = error; updatedAt = Instant.now(); }
    public void uncertain(String error) { status = "RECONCILIATION_REQUIRED"; safeError = error; updatedAt = Instant.now(); }
    public void cancelled() { status = "CANCELLED"; safeError = null; updatedAt = Instant.now(); }
    public void emailSending() { emailStatus = "SENDING"; updatedAt = Instant.now(); }
    public void emailSent() { emailStatus = "SENT"; updatedAt = Instant.now(); }
    public void emailFailed(String error) { emailStatus = "FAILED"; safeError = error; updatedAt = Instant.now(); }
    public UUID getId() { return id; }
    public Account getAccount() { return account; }
    public String getCurrency() { return currency; }
    public String getVendorId() { return vendorId; }
    public String getStatus() { return status; }
    public String getPartnerSnapshot() { return partnerSnapshot; }
    public String getItemsJson() { return itemsJson; }
    public String getSettingsJson() { return settingsJson; }
    public BigDecimal getNetTotal() { return netTotal; }
    public BigDecimal getVatTotal() { return vatTotal; }
    public BigDecimal getGrossTotal() { return grossTotal; }
    public BigDecimal getAgreedCustomerTotal() { return agreedCustomerTotal; }
    public String getInvoiceComment() { return invoiceComment; }
    public LocalDate getFulfillmentDate() { return fulfillmentDate; }
    public LocalDate getDueDate() { return dueDate; }
    public Long getBillingoPartnerId() { return billingoPartnerId; }
    public Long getBillingoDocumentId() { return billingoDocumentId; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public LocalDate getIssueDate() { return issueDate; }
    public String getEmailStatus() { return emailStatus; }
    public String getSafeError() { return safeError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getIssuedAt() { return issuedAt; }
    public UUID getBatchItemId() { return batchItemId; }
    public List<CustomerInvoiceShipment> getShipments() { return shipments; }
}
