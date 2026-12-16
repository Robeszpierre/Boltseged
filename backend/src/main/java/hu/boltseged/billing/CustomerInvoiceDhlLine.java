package hu.boltseged.billing;

import hu.boltseged.billing.reconciliation.DhlInvoiceShipmentLine;
import hu.boltseged.shipment.Shipment;
import jakarta.persistence.*;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "customer_invoice_dhl_lines")
@IdClass(CustomerInvoiceDhlLine.Key.class)
public class CustomerInvoiceDhlLine {
    @Id @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "invoice_id")
    private CustomerInvoice invoice;
    @Id @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "dhl_invoice_line_id", unique = true)
    private DhlInvoiceShipmentLine line;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "shipment_id")
    private Shipment shipment;
    private String status;
    private Instant reservedAt;
    private Instant billedAt;

    protected CustomerInvoiceDhlLine() {}

    public CustomerInvoiceDhlLine(CustomerInvoice invoice, DhlInvoiceShipmentLine line, Shipment shipment) {
        this.invoice = invoice;
        this.line = line;
        this.shipment = shipment;
        status = "RESERVED";
        reservedAt = Instant.now();
    }

    public void billed() { status = "BILLED"; billedAt = Instant.now(); }
    public CustomerInvoice getInvoice() { return invoice; }
    public DhlInvoiceShipmentLine getLine() { return line; }
    public Shipment getShipment() { return shipment; }
    public String getStatus() { return status; }
    public Instant getBilledAt() { return billedAt; }

    public static class Key implements Serializable {
        private UUID invoice;
        private UUID line;
        public Key() {}
        @Override public boolean equals(Object value) {
            return value instanceof Key key && Objects.equals(invoice, key.invoice) && Objects.equals(line, key.line);
        }
        @Override public int hashCode() { return Objects.hash(invoice, line); }
    }
}
