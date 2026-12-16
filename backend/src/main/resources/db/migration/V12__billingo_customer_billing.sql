ALTER TABLE accounts
    ADD COLUMN billingo_partner_id BIGINT,
    ADD COLUMN billingo_partner_sync_status VARCHAR(30),
    ADD COLUMN billingo_partner_fingerprint VARCHAR(64);

CREATE TABLE billingo_settings (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    document_block_id BIGINT,
    bank_account_id BIGINT,
    payment_method VARCHAR(40) NOT NULL DEFAULT 'wire_transfer',
    payment_deadline_days INTEGER NOT NULL DEFAULT 8,
    language VARCHAR(5) NOT NULL DEFAULT 'hu',
    automatic_email BOOLEAN NOT NULL DEFAULT FALSE,
    unit_price_type VARCHAR(10),
    freight_vat_code VARCHAR(30),
    freight_vat_percent NUMERIC(7,4),
    customs_duty_vat_code VARCHAR(30),
    customs_duty_vat_percent NUMERIC(7,4),
    import_vat_vat_code VARCHAR(30),
    import_vat_vat_percent NUMERIC(7,4),
    dd_handling_vat_code VARCHAR(30),
    dd_handling_vat_percent NUMERIC(7,4),
    other_vat_code VARCHAR(30),
    other_vat_percent NUMERIC(7,4),
    updated_at TIMESTAMPTZ NOT NULL
);

INSERT INTO billingo_settings (id, updated_at) VALUES (1, CURRENT_TIMESTAMP);

CREATE TABLE customer_billing_breakdowns (
    id UUID PRIMARY KEY,
    snapshot_id UUID NOT NULL UNIQUE REFERENCES shipment_billing_snapshots(id),
    shipment_id UUID NOT NULL UNIQUE REFERENCES shipments(id),
    currency VARCHAR(3) NOT NULL,
    freight_amount NUMERIC(18,2) NOT NULL,
    customs_duty_amount NUMERIC(18,2) NOT NULL,
    import_vat_amount NUMERIC(18,2) NOT NULL,
    dd_handling_amount NUMERIC(18,2) NOT NULL,
    other_amount NUMERIC(18,2) NOT NULL,
    total_amount NUMERIC(18,2) NOT NULL,
    items_json JSONB NOT NULL,
    parameters_json JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE customer_invoices (
    id UUID PRIMARY KEY,
    account_id UUID NOT NULL REFERENCES accounts(id),
    currency VARCHAR(3) NOT NULL,
    vendor_id VARCHAR(50) NOT NULL UNIQUE,
    status VARCHAR(40) NOT NULL,
    partner_snapshot JSONB NOT NULL,
    items_json JSONB NOT NULL,
    settings_json JSONB NOT NULL,
    net_total NUMERIC(18,2),
    vat_total NUMERIC(18,2),
    gross_total NUMERIC(18,2),
    agreed_customer_total NUMERIC(18,2) NOT NULL,
    fulfillment_date DATE NOT NULL,
    due_date DATE NOT NULL,
    billingo_partner_id BIGINT,
    billingo_document_id BIGINT UNIQUE,
    invoice_number VARCHAR(100),
    issue_date DATE,
    email_status VARCHAR(30) NOT NULL DEFAULT 'NOT_REQUESTED',
    safe_error TEXT,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    issued_at TIMESTAMPTZ,
    version BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE customer_invoice_shipments (
    invoice_id UUID NOT NULL REFERENCES customer_invoices(id) ON DELETE CASCADE,
    shipment_id UUID NOT NULL UNIQUE REFERENCES shipments(id),
    billing_snapshot_id UUID NOT NULL REFERENCES shipment_billing_snapshots(id),
    breakdown_id UUID NOT NULL REFERENCES customer_billing_breakdowns(id),
    allocation_json JSONB NOT NULL,
    PRIMARY KEY (invoice_id, shipment_id)
);

CREATE INDEX idx_customer_invoices_account_created ON customer_invoices(account_id, created_at DESC);
CREATE INDEX idx_customer_invoices_status ON customer_invoices(status);
CREATE INDEX idx_customer_invoice_shipments_invoice ON customer_invoice_shipments(invoice_id);
CREATE INDEX idx_customer_billing_breakdowns_shipment ON customer_billing_breakdowns(shipment_id);
