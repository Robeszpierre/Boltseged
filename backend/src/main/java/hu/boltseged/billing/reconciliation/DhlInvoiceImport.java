package hu.boltseged.billing.reconciliation;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "dhl_invoice_imports")
public class DhlInvoiceImport {
    @Id private UUID id;
    private String invoiceNumber;
    private String originalInvoiceNumber;
    private String invoiceIdentifier;
    private String contentFingerprint;
    private String invoiceType;
    private LocalDate invoiceDate;
    private LocalDate dueDate;
    private String currency;
    private String billingAccount;
    private String originalFilename;
    private String fileSha256;
    private BigDecimal headerTotalExclVat;
    private BigDecimal headerTotalInclVat;
    private BigDecimal headerTax;
    private String status;
    private Instant importedAt;
    private UUID importedBy;

    protected DhlInvoiceImport() {}

    public DhlInvoiceImport(String invoiceNumber, String originalInvoiceNumber, String invoiceIdentifier,
                            String contentFingerprint, String invoiceType, LocalDate invoiceDate, LocalDate dueDate,
                            String currency, String billingAccount, String originalFilename, String fileSha256,
                            BigDecimal headerTotalExclVat, BigDecimal headerTotalInclVat, BigDecimal headerTax,
                            UUID importedBy) {
        this.id = UUID.randomUUID();
        this.invoiceNumber = invoiceNumber;
        this.originalInvoiceNumber = originalInvoiceNumber;
        this.invoiceIdentifier = invoiceIdentifier;
        this.contentFingerprint = contentFingerprint;
        this.invoiceType = invoiceType;
        this.invoiceDate = invoiceDate;
        this.dueDate = dueDate;
        this.currency = currency;
        this.billingAccount = billingAccount;
        this.originalFilename = originalFilename;
        this.fileSha256 = fileSha256;
        this.headerTotalExclVat = headerTotalExclVat;
        this.headerTotalInclVat = headerTotalInclVat;
        this.headerTax = headerTax;
        this.status = "IMPORTED";
        this.importedAt = Instant.now();
        this.importedBy = importedBy;
    }

    public void conflict() { this.status = "CONFLICT"; }
    public UUID getId() { return id; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public String getOriginalInvoiceNumber() { return originalInvoiceNumber; }
    public String getInvoiceIdentifier() { return invoiceIdentifier; }
    public String getContentFingerprint() { return contentFingerprint; }
    public String getInvoiceType() { return invoiceType; }
    public LocalDate getInvoiceDate() { return invoiceDate; }
    public LocalDate getDueDate() { return dueDate; }
    public String getCurrency() { return currency; }
    public String getBillingAccount() { return billingAccount; }
    public String getOriginalFilename() { return originalFilename; }
    public String getFileSha256() { return fileSha256; }
    public BigDecimal getHeaderTotalExclVat() { return headerTotalExclVat; }
    public BigDecimal getHeaderTotalInclVat() { return headerTotalInclVat; }
    public BigDecimal getHeaderTax() { return headerTax; }
    public String getStatus() { return status; }
    public Instant getImportedAt() { return importedAt; }
}
