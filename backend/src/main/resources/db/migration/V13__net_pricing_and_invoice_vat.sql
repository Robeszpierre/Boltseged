ALTER TABLE shipment_billing_snapshots
    ADD COLUMN pricing_basis VARCHAR(20) NOT NULL DEFAULT 'GROSS_V1';

ALTER TABLE customer_invoices
    ADD COLUMN invoice_comment TEXT;

UPDATE billingo_settings
SET unit_price_type = 'net';

ALTER TABLE billingo_settings
    ALTER COLUMN unit_price_type SET DEFAULT 'net',
    ALTER COLUMN unit_price_type SET NOT NULL;
