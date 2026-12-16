ALTER TABLE accounts
    ADD COLUMN customer_billing_excluded BOOLEAN NOT NULL DEFAULT FALSE;
