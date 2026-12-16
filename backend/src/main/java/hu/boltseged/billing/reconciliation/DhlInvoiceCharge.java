package hu.boltseged.billing.reconciliation;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "dhl_invoice_charges")
public class DhlInvoiceCharge {
    @Id private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "shipment_line_id")
    private DhlInvoiceShipmentLine shipmentLine;
    private Integer position;
    private String code;
    private String name;
    private BigDecimal charge;
    private String taxCode;
    private BigDecimal tax;
    private BigDecimal discount;
    private BigDecimal total;

    protected DhlInvoiceCharge() {}
    public DhlInvoiceCharge(DhlInvoiceShipmentLine line, int position, String code, String name,
                            BigDecimal charge, String taxCode, BigDecimal tax, BigDecimal discount,
                            BigDecimal total) {
        this.id = UUID.randomUUID(); this.shipmentLine = line; this.position = position; this.code = code;
        this.name = name; this.charge = charge; this.taxCode = taxCode; this.tax = tax;
        this.discount = discount; this.total = total;
    }
    public Integer getPosition() { return position; }
    public String getCode() { return code; }
    public String getName() { return name; }
    public BigDecimal getCharge() { return charge; }
    public String getTaxCode() { return taxCode; }
    public BigDecimal getTax() { return tax; }
    public BigDecimal getDiscount() { return discount; }
    public BigDecimal getTotal() { return total; }
}
