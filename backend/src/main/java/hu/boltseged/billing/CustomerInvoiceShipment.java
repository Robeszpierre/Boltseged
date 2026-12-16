package hu.boltseged.billing;

import hu.boltseged.billing.reconciliation.ShipmentBillingSnapshot;
import hu.boltseged.shipment.Shipment;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "customer_invoice_shipments")
@IdClass(CustomerInvoiceShipment.Key.class)
public class CustomerInvoiceShipment {
    @Id @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "invoice_id") private CustomerInvoice invoice;
    @Id @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "shipment_id") private Shipment shipment;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "billing_snapshot_id") private ShipmentBillingSnapshot billingSnapshot;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "breakdown_id") private CustomerBillingBreakdown breakdown;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition = "jsonb") private String allocationJson;

    protected CustomerInvoiceShipment() {}
    public CustomerInvoiceShipment(CustomerInvoice invoice, Shipment shipment, ShipmentBillingSnapshot snapshot,
                                   CustomerBillingBreakdown breakdown, String allocationJson) {
        this.invoice = invoice; this.shipment = shipment; billingSnapshot = snapshot;
        this.breakdown = breakdown; this.allocationJson = allocationJson;
    }
    public CustomerInvoiceShipment(CustomerInvoice invoice, Shipment shipment, String allocationJson) {
        this(invoice, shipment, null, null, allocationJson);
    }
    public CustomerInvoice getInvoice() { return invoice; }
    public Shipment getShipment() { return shipment; }
    public ShipmentBillingSnapshot getBillingSnapshot() { return billingSnapshot; }
    public CustomerBillingBreakdown getBreakdown() { return breakdown; }
    public String getAllocationJson() { return allocationJson; }

    public static class Key implements Serializable {
        private UUID invoice; private UUID shipment;
        public Key() {}
        @Override public boolean equals(Object o) { return o instanceof Key key && Objects.equals(invoice, key.invoice) && Objects.equals(shipment, key.shipment); }
        @Override public int hashCode() { return Objects.hash(invoice, shipment); }
    }
}
