-- saas: payments and reconciliation (BR-SAAS-016, Phase 2).
--   * saas.payment [T]: one attempt to pay an invoice: online through a payment gateway adapter (GATEWAY, PENDING
--     until the gateway's signed callback), a bank transfer matched from a statement (BANK_TRANSFER) or recorded by
--     the operator (MANUAL). Only SUCCEEDED payments count towards the invoice's paid_amount.
--   * saas.bank_statement_line [P]: lines of the vendor's bank statements imported by the operator; matched to an
--     invoice by the payment reference in the transfer content (YH + digits), else left UNMATCHED for a manual match.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.payment (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  invoice_id         uuid        NOT NULL,
  method             text        NOT NULL,
  provider           text,
  provider_txn_id    text,
  amount             sys.money_amount NOT NULL,
  currency_code      sys.currency_code NOT NULL DEFAULT 'VND',
  status             text        NOT NULL DEFAULT 'PENDING',
  checkout_url       text,
  statement_line_id  uuid,                                  -- saas.bank_statement_line (soft: platform table)
  reference          text,
  failure            text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  paid_at            timestamptz,
  CONSTRAINT payment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT payment_invoice_fk FOREIGN KEY (tenant_id, invoice_id) REFERENCES saas.invoice (tenant_id, id),
  CONSTRAINT payment_method_ck CHECK (method IN ('GATEWAY', 'BANK_TRANSFER', 'MANUAL')),
  CONSTRAINT payment_status_ck CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
  CONSTRAINT payment_amount_ck CHECK (amount > 0),
  CONSTRAINT payment_paid_ck CHECK ((status = 'SUCCEEDED') = (paid_at IS NOT NULL))
);
CREATE UNIQUE INDEX payment_provider_txn_uq ON saas.payment (provider, provider_txn_id) WHERE provider_txn_id IS NOT NULL;
CREATE INDEX payment_invoice_ix ON saas.payment (tenant_id, invoice_id);
COMMENT ON TABLE saas.payment IS '[T] Payments of subscription invoices (BR-SAAS-016): gateway, bank transfer, manual.';
COMMENT ON COLUMN saas.payment.invoice_id IS 'pii:P0';
COMMENT ON COLUMN saas.payment.method IS 'pii:P0 GATEWAY | BANK_TRANSFER | MANUAL';
COMMENT ON COLUMN saas.payment.provider IS 'pii:P0 gateway adapter code (VNPAY, MOMO, DEV …)';
COMMENT ON COLUMN saas.payment.provider_txn_id IS 'pii:P0 transaction id at the gateway';
COMMENT ON COLUMN saas.payment.amount IS 'pii:P0 VND';
COMMENT ON COLUMN saas.payment.status IS 'pii:P0 PENDING | SUCCEEDED | FAILED | CANCELLED';
COMMENT ON COLUMN saas.payment.checkout_url IS 'pii:P0 where the payer completes an online payment';
COMMENT ON COLUMN saas.payment.statement_line_id IS 'pii:P0 bank statement line it came from';
COMMENT ON COLUMN saas.payment.reference IS 'pii:P0 bank / receipt reference of a manual payment';
COMMENT ON COLUMN saas.payment.failure IS 'pii:P0 gateway failure reason';
COMMENT ON COLUMN saas.payment.created_by IS 'pii:P1 tenant user or platform operator id';
CALL sys.enable_tenant_rls('saas.payment');
CREATE POLICY platform_all ON saas.payment FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.payment TO yhrm_platform;
GRANT SELECT ON saas.payment TO yhrm_app_saas;

CREATE TABLE saas.bank_statement_line (
  id                uuid        NOT NULL DEFAULT sys.uuid_v7(),
  statement_ref     text        NOT NULL,                 -- import batch (file name / statement number)
  bank_txn_ref      text        NOT NULL,                 -- the bank's transaction reference
  value_date        date        NOT NULL,
  amount            sys.money_amount NOT NULL,
  content           text        NOT NULL,                 -- transfer content as printed by the bank
  status            text        NOT NULL DEFAULT 'UNMATCHED',
  tenant_id         uuid,                                 -- -> saas.tenant (soft)
  invoice_id        uuid,
  payment_id        uuid,
  note              text,
  matched_by        uuid,
  matched_at        timestamptz,
  created_by        uuid,
  created_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT bank_statement_line_pk PRIMARY KEY (id),
  CONSTRAINT bank_statement_line_ref_uq UNIQUE (bank_txn_ref),
  CONSTRAINT bank_statement_line_status_ck CHECK (status IN ('UNMATCHED', 'MATCHED', 'IGNORED')),
  CONSTRAINT bank_statement_line_amount_ck CHECK (amount > 0),
  CONSTRAINT bank_statement_line_match_ck CHECK ((status = 'MATCHED') = (payment_id IS NOT NULL))
);
COMMENT ON TABLE saas.bank_statement_line IS
  '[P] Incoming transfers of the vendor bank statements and their reconciliation (BR-SAAS-016).';
COMMENT ON COLUMN saas.bank_statement_line.statement_ref IS 'pii:P0';
COMMENT ON COLUMN saas.bank_statement_line.bank_txn_ref IS 'pii:P0';
COMMENT ON COLUMN saas.bank_statement_line.value_date IS 'pii:P0';
COMMENT ON COLUMN saas.bank_statement_line.amount IS 'pii:P0 VND';
COMMENT ON COLUMN saas.bank_statement_line.content IS 'pii:P1 transfer content (may name the payer company)';
COMMENT ON COLUMN saas.bank_statement_line.status IS 'pii:P0 UNMATCHED | MATCHED | IGNORED';
COMMENT ON COLUMN saas.bank_statement_line.note IS 'pii:P0 why ignored / matched by hand';
COMMENT ON COLUMN saas.bank_statement_line.matched_by IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.bank_statement_line.created_by IS 'pii:P1 platform operator id';
CREATE INDEX bank_statement_line_status_ix ON saas.bank_statement_line (status, value_date);
GRANT SELECT, INSERT, UPDATE ON saas.bank_statement_line TO yhrm_platform;
