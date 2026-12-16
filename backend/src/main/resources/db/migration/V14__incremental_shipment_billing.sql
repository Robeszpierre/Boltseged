ALTER TABLE customer_invoice_shipments
    DROP CONSTRAINT customer_invoice_shipments_shipment_id_key;

ALTER TABLE customer_invoice_shipments
    ALTER COLUMN billing_snapshot_id DROP NOT NULL,
    ALTER COLUMN breakdown_id DROP NOT NULL;

CREATE TABLE customer_invoice_dhl_lines (
    invoice_id UUID NOT NULL REFERENCES customer_invoices(id) ON DELETE CASCADE,
    dhl_invoice_line_id UUID NOT NULL UNIQUE REFERENCES dhl_invoice_shipment_lines(id),
    shipment_id UUID NOT NULL REFERENCES shipments(id),
    status VARCHAR(20) NOT NULL,
    reserved_at TIMESTAMPTZ NOT NULL,
    billed_at TIMESTAMPTZ,
    PRIMARY KEY (invoice_id, dhl_invoice_line_id)
);

CREATE INDEX idx_customer_invoice_dhl_lines_shipment
    ON customer_invoice_dhl_lines(shipment_id, status);
