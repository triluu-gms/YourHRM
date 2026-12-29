-- saas: customer credit balance of a tenant's billing (BR-SAAS-015/016, D-dev1-09/14).
--   * saas.billing_credit [T]: ledger of the tenant's credit balance (số dư có) with the vendor: CREDIT entries
--     (overpayment, downward adjustment or replacement below what was paid), APPLIED entries (allocated automatically
--     to the oldest unpaid invoice, then to the next ones when issued) and REFUND entries (manual, reason + audit).
--     Never a negative line on an e-invoice and never a change of an issued invoice: the credit only shows on the
--     statement, the e-mails and the receivables screens. balance = sum(CREDIT) - sum(APPLIED) - sum(REFUND).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.billing_credit (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  billing_party_id   uuid,                                  -- saas.billing_party (soft)
  entry_type         text        NOT NULL,
  source             text,
  amount             sys.money_amount NOT NULL,
  currency_code      sys.currency_code NOT NULL DEFAULT 'VND',
  invoice_id         uuid,                                  -- the invoice the credit came from / was applied to
  payment_id         uuid,
  note               text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT billing_credit_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT billing_credit_invoice_fk FOREIGN KEY (tenant_id, invoice_id) REFERENCES saas.invoice (tenant_id, id),
  CONSTRAINT billing_credit_type_ck CHECK (entry_type IN ('CREDIT', 'APPLIED', 'REFUND')),
  CONSTRAINT billing_credit_source_ck CHECK (
    (entry_type = 'CREDIT') = (source IS NOT NULL)
    AND (source IS NULL OR source IN ('OVERPAYMENT', 'ADJUSTMENT', 'REPLACEMENT'))),
  CONSTRAINT billing_credit_amount_ck CHECK (amount > 0),
  CONSTRAINT billing_credit_refund_ck CHECK (entry_type <> 'REFUND' OR note IS NOT NULL)
);
CREATE INDEX billing_credit_tenant_ix ON saas.billing_credit (tenant_id, created_at);
COMMENT ON TABLE saas.billing_credit IS '[T] Credit balance ledger of a tenant (D-dev1-09/14): credit, applied, refund.';
COMMENT ON COLUMN saas.billing_credit.billing_party_id IS 'pii:P0';
COMMENT ON COLUMN saas.billing_credit.entry_type IS 'pii:P0 CREDIT | APPLIED | REFUND';
COMMENT ON COLUMN saas.billing_credit.source IS 'pii:P0 OVERPAYMENT | ADJUSTMENT | REPLACEMENT (CREDIT only)';
COMMENT ON COLUMN saas.billing_credit.amount IS 'pii:P0 VND, always positive';
COMMENT ON COLUMN saas.billing_credit.invoice_id IS 'pii:P0';
COMMENT ON COLUMN saas.billing_credit.payment_id IS 'pii:P0';
COMMENT ON COLUMN saas.billing_credit.note IS 'pii:P0 reason of a refund / matching note';
COMMENT ON COLUMN saas.billing_credit.created_by IS 'pii:P1 platform operator id';
CALL sys.enable_tenant_rls('saas.billing_credit');
CREATE POLICY platform_all ON saas.billing_credit FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.billing_credit TO yhrm_platform;
GRANT SELECT ON saas.billing_credit TO yhrm_app_saas;
CREATE TRIGGER billing_credit_append_only BEFORE UPDATE OR DELETE ON saas.billing_credit
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();
