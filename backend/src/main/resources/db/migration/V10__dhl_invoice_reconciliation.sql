CREATE TABLE dhl_invoice_import_jobs (
  id UUID PRIMARY KEY,
  status VARCHAR(30) NOT NULL,
  submitted_by UUID REFERENCES accounts(id),
  submitted_at TIMESTAMPTZ NOT NULL,
  started_at TIMESTAMPTZ,
  completed_at TIMESTAMPTZ,
  processed_files INTEGER NOT NULL DEFAULT 0,
  new_invoices INTEGER NOT NULL DEFAULT 0,
  duplicate_invoices INTEGER NOT NULL DEFAULT 0,
  imported_lines INTEGER NOT NULL DEFAULT 0,
  matched_lines INTEGER NOT NULL DEFAULT 0,
  unmatched_lines INTEGER NOT NULL DEFAULT 0,
  conflicting_invoices INTEGER NOT NULL DEFAULT 0,
  failed_files INTEGER NOT NULL DEFAULT 0,
  totals_by_currency JSONB NOT NULL DEFAULT '{}',
  file_results JSONB NOT NULL DEFAULT '[]'
);

CREATE TABLE dhl_invoice_imports (
  id UUID PRIMARY KEY,
  invoice_number VARCHAR(100) NOT NULL,
  original_invoice_number VARCHAR(100),
  invoice_identifier VARCHAR(255) NOT NULL UNIQUE,
  content_fingerprint VARCHAR(64) NOT NULL,
  invoice_type VARCHAR(80),
  invoice_date DATE,
  due_date DATE,
  currency VARCHAR(3) NOT NULL,
  billing_account VARCHAR(100),
  original_filename VARCHAR(500) NOT NULL,
  file_sha256 VARCHAR(64) NOT NULL UNIQUE,
  header_total_excl_vat NUMERIC(18,2),
  header_total_incl_vat NUMERIC(18,2),
  header_tax NUMERIC(18,2),
  status VARCHAR(30) NOT NULL,
  imported_at TIMESTAMPTZ NOT NULL,
  imported_by UUID REFERENCES accounts(id)
);

CREATE TABLE dhl_invoice_shipment_lines (
  id UUID PRIMARY KEY,
  invoice_import_id UUID NOT NULL REFERENCES dhl_invoice_imports(id) ON DELETE CASCADE,
  shipment_id UUID REFERENCES shipments(id),
  shipment_number VARCHAR(100) NOT NULL,
  shipment_date DATE,
  product_code VARCHAR(30),
  product_name VARCHAR(255),
  pieces INTEGER,
  currency VARCHAR(3) NOT NULL,
  amount_excl_vat NUMERIC(18,2) NOT NULL,
  amount_incl_vat NUMERIC(18,2) NOT NULL,
  total_tax NUMERIC(18,2) NOT NULL,
  weight_charge NUMERIC(18,2),
  total_extra_charges NUMERIC(18,2),
  line_classification VARCHAR(30) NOT NULL,
  matching_status VARCHAR(30) NOT NULL,
  stable_row_identity VARCHAR(64) NOT NULL,
  raw_row JSONB,
  created_at TIMESTAMPTZ NOT NULL,
  UNIQUE(invoice_import_id, stable_row_identity)
);

CREATE TABLE dhl_invoice_charges (
  id UUID PRIMARY KEY,
  shipment_line_id UUID NOT NULL REFERENCES dhl_invoice_shipment_lines(id) ON DELETE CASCADE,
  position INTEGER NOT NULL,
  code VARCHAR(30),
  name VARCHAR(500),
  charge NUMERIC(18,2),
  tax_code VARCHAR(30),
  tax NUMERIC(18,2),
  discount NUMERIC(18,2),
  total NUMERIC(18,2),
  UNIQUE(shipment_line_id, position)
);

CREATE TABLE shipment_billing_snapshots (
  id UUID PRIMARY KEY,
  shipment_id UUID NOT NULL UNIQUE REFERENCES shipments(id),
  currency VARCHAR(3) NOT NULL,
  actual_freight_cost NUMERIC(18,2) NOT NULL,
  actual_duties_taxes_cost NUMERIC(18,2) NOT NULL,
  actual_other_cost NUMERIC(18,2) NOT NULL,
  actual_dhl_total NUMERIC(18,2) NOT NULL,
  dhl_net_amount NUMERIC(18,2) NOT NULL,
  dhl_tax_amount NUMERIC(18,2) NOT NULL,
  pricing_type VARCHAR(20) NOT NULL,
  pricing_value NUMERIC(18,4) NOT NULL,
  shipment_markup NUMERIC(18,2) NOT NULL,
  duty_tax_paid_cost NUMERIC(18,2) NOT NULL,
  duty_tax_paid_markup NUMERIC(18,2) NOT NULL,
  final_customer_price NUMERIC(18,2) NOT NULL,
  total_margin NUMERIC(18,2) NOT NULL,
  invoice_numbers TEXT NOT NULL,
  finalized_at TIMESTAMPTZ NOT NULL,
  finalized_by UUID REFERENCES accounts(id),
  billed_at TIMESTAMPTZ,
  billed_by UUID REFERENCES accounts(id)
);

CREATE INDEX idx_dhl_invoice_imports_invoice_date ON dhl_invoice_imports(invoice_date);
CREATE INDEX idx_dhl_invoice_imports_billing_account ON dhl_invoice_imports(billing_account, invoice_number);
CREATE INDEX idx_dhl_invoice_lines_shipment_number ON dhl_invoice_shipment_lines(shipment_number);
CREATE INDEX idx_dhl_invoice_lines_shipment_id ON dhl_invoice_shipment_lines(shipment_id);
CREATE INDEX idx_dhl_invoice_lines_matching ON dhl_invoice_shipment_lines(matching_status);
CREATE INDEX idx_dhl_invoice_lines_classification ON dhl_invoice_shipment_lines(line_classification);
CREATE INDEX idx_dhl_invoice_charges_code ON dhl_invoice_charges(code);
CREATE INDEX idx_billing_snapshots_finalized_at ON shipment_billing_snapshots(finalized_at);
