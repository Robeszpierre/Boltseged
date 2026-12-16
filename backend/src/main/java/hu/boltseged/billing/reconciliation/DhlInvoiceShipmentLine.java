package hu.boltseged.billing.reconciliation;

import hu.boltseged.shipment.Shipment;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "dhl_invoice_shipment_lines")
public class DhlInvoiceShipmentLine {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "invoice_import_id")
    private DhlInvoiceImport invoiceImport;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "shipment_id")
    private Shipment shipment;
    private String shipmentNumber;
    private LocalDate shipmentDate;
    private String productCode;
    private String productName;
    private Integer pieces;
    private String currency;
    private BigDecimal amountExclVat;
    private BigDecimal amountInclVat;
    private BigDecimal totalTax;
    private BigDecimal weightCharge;
    private BigDecimal totalExtraCharges;
    private String lineClassification;
    private String matchingStatus;
    private String stableRowIdentity;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String rawRow;
    private Instant createdAt;
    @OneToMany(mappedBy = "shipmentLine", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<DhlInvoiceCharge> charges = new ArrayList<>();

    protected DhlInvoiceShipmentLine() {}

    public DhlInvoiceShipmentLine(DhlInvoiceImport invoiceImport, Shipment shipment, String shipmentNumber,
                                  LocalDate shipmentDate, String productCode, String productName, Integer pieces,
                                  String currency, BigDecimal amountExclVat, BigDecimal amountInclVat,
                                  BigDecimal totalTax, BigDecimal weightCharge, BigDecimal totalExtraCharges,
                                  String lineClassification, String matchingStatus, String stableRowIdentity,
                                  String rawRow) {
        this.id = UUID.randomUUID();
        this.invoiceImport = invoiceImport;
        this.shipment = shipment;
        this.shipmentNumber = shipmentNumber;
        this.shipmentDate = shipmentDate;
        this.productCode = productCode;
        this.productName = productName;
        this.pieces = pieces;
        this.currency = currency;
        this.amountExclVat = amountExclVat;
        this.amountInclVat = amountInclVat;
        this.totalTax = totalTax;
        this.weightCharge = weightCharge;
        this.totalExtraCharges = totalExtraCharges;
        this.lineClassification = lineClassification;
        this.matchingStatus = matchingStatus;
        this.stableRowIdentity = stableRowIdentity;
        this.rawRow = rawRow;
        this.createdAt = Instant.now();
    }

    public void addCharge(DhlInvoiceCharge charge) { charges.add(charge); }
    public void match(Shipment value) { shipment = value; matchingStatus = "MATCHED"; }
    public void reviewRequired() { shipment = null; matchingStatus = "REVIEW_REQUIRED"; }
    public UUID getId() { return id; }
    public DhlInvoiceImport getInvoiceImport() { return invoiceImport; }
    public Shipment getShipment() { return shipment; }
    public String getShipmentNumber() { return shipmentNumber; }
    public LocalDate getShipmentDate() { return shipmentDate; }
    public String getProductCode() { return productCode; }
    public String getProductName() { return productName; }
    public Integer getPieces() { return pieces; }
    public String getCurrency() { return currency; }
    public BigDecimal getAmountExclVat() { return amountExclVat; }
    public BigDecimal getAmountInclVat() { return amountInclVat; }
    public BigDecimal getTotalTax() { return totalTax; }
    public BigDecimal getWeightCharge() { return weightCharge; }
    public BigDecimal getTotalExtraCharges() { return totalExtraCharges; }
    public String getLineClassification() { return lineClassification; }
    public String getMatchingStatus() { return matchingStatus; }
    public String getStableRowIdentity() { return stableRowIdentity; }
    public String getRawRow() { return rawRow; }
    public List<DhlInvoiceCharge> getCharges() { return charges; }
}
