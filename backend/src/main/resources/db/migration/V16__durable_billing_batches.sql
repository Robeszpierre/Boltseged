CREATE TABLE billing_batches (
    id UUID PRIMARY KEY,
    status VARCHAR(30) NOT NULL,
    fulfillment_date DATE NOT NULL,
    automatic_email BOOLEAN NOT NULL,
    fingerprint VARCHAR(64) NOT NULL,
    totals_json JSONB NOT NULL,
    skipped_json JSONB NOT NULL,
    created_by UUID NOT NULL REFERENCES accounts(id),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    completed_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uq_billing_batches_active
    ON billing_batches ((1)) WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE billing_batch_items (
    id UUID PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES billing_batches(id) ON DELETE CASCADE,
    account_id UUID NOT NULL REFERENCES accounts(id),
    currency VARCHAR(3) NOT NULL,
    shipment_ids JSONB NOT NULL,
    dhl_line_ids JSONB NOT NULL,
    preview_json JSONB NOT NULL,
    status VARCHAR(30) NOT NULL,
    customer_net NUMERIC(19,2) NOT NULL,
    dhl_net NUMERIC(19,2) NOT NULL,
    net_margin NUMERIC(19,2) NOT NULL,
    customer_invoice_id UUID REFERENCES customer_invoices(id),
    safe_error TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    UNIQUE (batch_id, account_id, currency)
);

ALTER TABLE customer_invoices ADD COLUMN batch_item_id UUID;
ALTER TABLE customer_invoices ADD CONSTRAINT uq_customer_invoices_batch_item UNIQUE (batch_item_id);
ALTER TABLE customer_invoices ADD CONSTRAINT fk_customer_invoices_batch_item
    FOREIGN KEY (batch_item_id) REFERENCES billing_batch_items(id);
CREATE INDEX idx_billing_batch_items_batch_status ON billing_batch_items(batch_id, status);
