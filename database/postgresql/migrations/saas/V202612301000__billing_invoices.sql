-- saas: subscription invoices and VN e-invoices, Phase 2 (BR-SAAS-014/015; R3-01 moved in-product invoicing to P2).
--   * saas.invoice: kind ORIGINAL | ADJUSTMENT | REPLACEMENT (hoa don dieu chinh / thay the, Decree 123/2020 as
--     amended by Decree 70/2025 [verify-legal]), the invoiced subscription and billing party, a snapshot of the buyer,
--     due date, payment reference, amounts paid / adjusted, and the e-invoice issued by the provider (series, number,
--     tax-authority code, lookup code). An issued invoice is never changed or deleted (trigger): corrections are new
--     ADJUSTMENT / REPLACEMENT invoices.
--   * saas.invoice_line: VAT category per line; lines of an issued invoice are immutable.
--   * saas.tenant_billing_profile [T]: payment terms and contract dunning steps of a tenant.
--   * saas.billing_notice [T]: e-mails the billing sends (invoice issued, dunning, trial, ownership), masked recipient.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE SEQUENCE saas.invoice_no_seq;
GRANT USAGE ON SEQUENCE saas.invoice_no_seq TO yhrm_platform;

ALTER TABLE saas.invoice ADD COLUMN kind text NOT NULL DEFAULT 'ORIGINAL';
ALTER TABLE saas.invoice ADD COLUMN adjusts_invoice_id uuid;
ALTER TABLE saas.invoice ADD COLUMN subscription_id uuid;
ALTER TABLE saas.invoice ADD COLUMN billing_party_id uuid;
ALTER TABLE saas.invoice ADD COLUMN billing_cycle text;
ALTER TABLE saas.invoice ADD COLUMN buyer_tax_code text;
ALTER TABLE saas.invoice ADD COLUMN buyer_name text;
ALTER TABLE saas.invoice ADD COLUMN buyer_address text;
ALTER TABLE saas.invoice ADD COLUMN buyer_email text;
ALTER TABLE saas.invoice ADD COLUMN vat_category text;
ALTER TABLE saas.invoice ADD COLUMN due_date date;
ALTER TABLE saas.invoice ADD COLUMN payment_ref text;
ALTER TABLE saas.invoice ADD COLUMN paid_amount sys.money_amount NOT NULL DEFAULT 0;
ALTER TABLE saas.invoice ADD COLUMN adjusted_amount sys.money_amount NOT NULL DEFAULT 0;
ALTER TABLE saas.invoice ADD COLUMN paid_at timestamptz;
ALTER TABLE saas.invoice ADD COLUMN reason text;
ALTER TABLE saas.invoice ADD COLUMN issued_at timestamptz;
ALTER TABLE saas.invoice ADD COLUMN issued_by uuid;
ALTER TABLE saas.invoice ADD COLUMN einvoice_status text NOT NULL DEFAULT 'NOT_SENT';
ALTER TABLE saas.invoice ADD COLUMN einvoice_provider text;
ALTER TABLE saas.invoice ADD COLUMN einvoice_series text;
ALTER TABLE saas.invoice ADD COLUMN einvoice_no text;
ALTER TABLE saas.invoice ADD COLUMN einvoice_issued_at timestamptz;
ALTER TABLE saas.invoice ADD COLUMN einvoice_error text;
ALTER TABLE saas.invoice ADD COLUMN warnings jsonb NOT NULL DEFAULT '[]'::jsonb;

ALTER TABLE saas.invoice ADD CONSTRAINT invoice_kind_ck CHECK (kind IN ('ORIGINAL', 'ADJUSTMENT', 'REPLACEMENT'));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_kind_ref_ck CHECK (
  (kind = 'ORIGINAL' AND adjusts_invoice_id IS NULL AND replaces_invoice_id IS NULL)
  OR (kind = 'ADJUSTMENT' AND adjusts_invoice_id IS NOT NULL AND replaces_invoice_id IS NULL)
  OR (kind = 'REPLACEMENT' AND replaces_invoice_id IS NOT NULL AND adjusts_invoice_id IS NULL));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_einvoice_status_ck
  CHECK (einvoice_status IN ('NOT_SENT', 'PENDING', 'ISSUED', 'FAILED'));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_einvoice_issued_ck
  CHECK (einvoice_status <> 'ISSUED' OR (einvoice_no IS NOT NULL AND einvoice_issued_at IS NOT NULL));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_cycle_ck
  CHECK (billing_cycle IS NULL OR billing_cycle IN ('MONTHLY', 'QUARTERLY', 'ANNUAL'));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_vat_category_ck
  CHECK (vat_category IS NULL OR vat_category IN ('RATE', 'EXEMPT', 'NOT_DECLARED'));
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_period_ck CHECK (period_to >= period_from);
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_paid_ck CHECK (paid_amount >= 0);
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_adjusts_fk FOREIGN KEY (tenant_id, adjusts_invoice_id)
  REFERENCES saas.invoice (tenant_id, id);
ALTER TABLE saas.invoice ADD CONSTRAINT invoice_replaces_fk FOREIGN KEY (tenant_id, replaces_invoice_id)
  REFERENCES saas.invoice (tenant_id, id);
CREATE UNIQUE INDEX invoice_payment_ref_uq ON saas.invoice (payment_ref) WHERE payment_ref IS NOT NULL;
CREATE UNIQUE INDEX invoice_einvoice_no_uq ON saas.invoice (einvoice_provider, einvoice_series, einvoice_no)
  WHERE einvoice_no IS NOT NULL;
-- one original invoice per tenant and period (re-generating a draft replaces it)
CREATE UNIQUE INDEX invoice_period_uq ON saas.invoice (tenant_id, period_from)
  WHERE kind = 'ORIGINAL' AND status <> 'CANCELLED';
CREATE INDEX invoice_due_ix ON saas.invoice (tenant_id, due_date) WHERE status IN ('ISSUED', 'SENT');

COMMENT ON COLUMN saas.invoice.invoice_no IS 'pii:P0 internal number YHRM-yyyyMM-nnnnnn (the e-invoice number is einvoice_no)';
COMMENT ON COLUMN saas.invoice.einvoice_code IS 'pii:P0 tax-authority code of the e-invoice (ma CQT)';
COMMENT ON COLUMN saas.invoice.lookup_code IS 'pii:P0 code the buyer looks the e-invoice up with';
COMMENT ON COLUMN saas.invoice.kind IS 'pii:P0 ORIGINAL | ADJUSTMENT (dieu chinh) | REPLACEMENT (thay the)';
COMMENT ON COLUMN saas.invoice.adjusts_invoice_id IS 'pii:P0 the invoice an ADJUSTMENT corrects';
COMMENT ON COLUMN saas.invoice.subscription_id IS 'pii:P0 the invoiced subscription';
COMMENT ON COLUMN saas.invoice.billing_party_id IS 'pii:P0 saas.billing_party invoiced';
COMMENT ON COLUMN saas.invoice.billing_cycle IS 'pii:P0';
COMMENT ON COLUMN saas.invoice.buyer_tax_code IS 'pii:P0 MST of the buying organisation (snapshot)';
COMMENT ON COLUMN saas.invoice.buyer_name IS 'pii:P0 buyer legal name (snapshot)';
COMMENT ON COLUMN saas.invoice.buyer_address IS 'pii:P0 buyer address (snapshot)';
COMMENT ON COLUMN saas.invoice.buyer_email IS 'pii:P2 e-mail the e-invoice goes to (snapshot)';
COMMENT ON COLUMN saas.invoice.vat_category IS 'pii:P0 RATE | EXEMPT | NOT_DECLARED [verify-legal]';
COMMENT ON COLUMN saas.invoice.due_date IS 'pii:P0 payment due date (dunning counts from it)';
COMMENT ON COLUMN saas.invoice.payment_ref IS 'pii:P0 code the bank transfer content must carry (reconciliation)';
COMMENT ON COLUMN saas.invoice.paid_amount IS 'pii:P0 VND received so far';
COMMENT ON COLUMN saas.invoice.adjusted_amount IS 'pii:P0 sum of the totals of the ADJUSTMENT invoices of this one';
COMMENT ON COLUMN saas.invoice.paid_at IS 'pii:P0 when it became PAID';
COMMENT ON COLUMN saas.invoice.reason IS 'pii:P1 reason of an adjustment / replacement (agreed with the buyer)';
COMMENT ON COLUMN saas.invoice.issued_at IS 'pii:P0';
COMMENT ON COLUMN saas.invoice.issued_by IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.invoice.einvoice_status IS 'pii:P0 NOT_SENT | PENDING | ISSUED | FAILED';
COMMENT ON COLUMN saas.invoice.einvoice_provider IS 'pii:P0 e-invoice provider adapter code';
COMMENT ON COLUMN saas.invoice.einvoice_series IS 'pii:P0 ky hieu hoa don';
COMMENT ON COLUMN saas.invoice.einvoice_no IS 'pii:P0 so hoa don given by the provider';
COMMENT ON COLUMN saas.invoice.einvoice_issued_at IS 'pii:P0';
COMMENT ON COLUMN saas.invoice.einvoice_error IS 'pii:P0 last provider error';
COMMENT ON COLUMN saas.invoice.warnings IS 'pii:P0 calculation warnings of the draft (items without price)';

ALTER TABLE saas.invoice_line ADD COLUMN vat_category text;
ALTER TABLE saas.invoice_line ADD COLUMN vat_amount sys.money_amount;
ALTER TABLE saas.invoice_line ADD COLUMN service_month text;
COMMENT ON COLUMN saas.invoice_line.vat_category IS 'pii:P0 RATE | EXEMPT | NOT_DECLARED';
COMMENT ON COLUMN saas.invoice_line.vat_amount IS 'pii:P0';
COMMENT ON COLUMN saas.invoice_line.service_month IS 'pii:P0 MM/yyyy the line bills, NULL for discounts';

-- An issued invoice is a legal document: no change to its content, never deleted (BR-SAAS-015).
CREATE OR REPLACE FUNCTION saas.tg_invoice_immutable()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' OR OLD.einvoice_status = 'ISSUED' THEN
      RAISE EXCEPTION 'invoice % is % and cannot be deleted', OLD.invoice_no, OLD.status USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (
       NEW.subtotal_amount IS DISTINCT FROM OLD.subtotal_amount OR NEW.vat_amount IS DISTINCT FROM OLD.vat_amount
       OR NEW.total_amount IS DISTINCT FROM OLD.total_amount OR NEW.issue_date IS DISTINCT FROM OLD.issue_date
       OR NEW.period_from IS DISTINCT FROM OLD.period_from OR NEW.period_to IS DISTINCT FROM OLD.period_to
       OR NEW.buyer_tax_code IS DISTINCT FROM OLD.buyer_tax_code OR NEW.buyer_name IS DISTINCT FROM OLD.buyer_name
       OR NEW.buyer_address IS DISTINCT FROM OLD.buyer_address OR NEW.kind IS DISTINCT FROM OLD.kind
       OR NEW.invoice_no IS DISTINCT FROM OLD.invoice_no OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR (OLD.einvoice_status = 'ISSUED' AND (NEW.einvoice_status <> 'ISSUED'
           OR NEW.einvoice_no IS DISTINCT FROM OLD.einvoice_no OR NEW.einvoice_series IS DISTINCT FROM OLD.einvoice_series
           OR NEW.einvoice_code IS DISTINCT FROM OLD.einvoice_code))
       OR NEW.status = 'DRAFT') THEN
    RAISE EXCEPTION 'invoice % is % and immutable', OLD.invoice_no, OLD.status USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_invoice_immutable BEFORE UPDATE OR DELETE ON saas.invoice
  FOR EACH ROW EXECUTE FUNCTION saas.tg_invoice_immutable();

CREATE OR REPLACE FUNCTION saas.tg_invoice_line_immutable()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE s text;
BEGIN
  SELECT status INTO s FROM saas.invoice
   WHERE tenant_id = coalesce(NEW.tenant_id, OLD.tenant_id) AND id = coalesce(NEW.invoice_id, OLD.invoice_id);
  IF s IS NOT NULL AND s <> 'DRAFT' THEN
    RAISE EXCEPTION 'the lines of a % invoice are immutable', s USING ERRCODE = '55000';
  END IF;
  RETURN coalesce(NEW, OLD);
END $$;
CREATE TRIGGER trg_invoice_line_immutable BEFORE INSERT OR UPDATE OR DELETE ON saas.invoice_line
  FOR EACH ROW EXECUTE FUNCTION saas.tg_invoice_line_immutable();

GRANT DELETE ON saas.invoice, saas.invoice_line TO yhrm_platform;   -- drafts only (triggers)

-- ---------------------------------------------------------------------------------------------------------------
-- Billing profile of a tenant  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_billing_profile (
  tenant_id              uuid        NOT NULL,
  id                     uuid        NOT NULL DEFAULT sys.uuid_v7(),
  payment_terms_days     int,                               -- NULL = platform default
  dunning_steps          jsonb,                             -- NULL = platform default; [{"day":1,"action":"REMIND"},..]
  dunning_suspended_at   timestamptz,                       -- set when dunning suspended the tenant
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  CONSTRAINT tenant_billing_profile_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_billing_profile_uq UNIQUE (tenant_id),
  CONSTRAINT tenant_billing_profile_terms_ck CHECK (payment_terms_days IS NULL OR payment_terms_days BETWEEN 0 AND 120)
);
COMMENT ON TABLE saas.tenant_billing_profile IS
  '[T] Contract billing terms of a tenant (BR-SAAS-017 P5: dunning days configurable per contract).';
COMMENT ON COLUMN saas.tenant_billing_profile.payment_terms_days IS 'pii:P0 days from issue to due date';
COMMENT ON COLUMN saas.tenant_billing_profile.dunning_steps IS 'pii:P0 contract dunning steps, NULL = default';
COMMENT ON COLUMN saas.tenant_billing_profile.dunning_suspended_at IS 'pii:P0 dunning suspended the tenant at';
COMMENT ON COLUMN saas.tenant_billing_profile.updated_by IS 'pii:P1 platform operator id';
CALL sys.enable_tenant_rls('saas.tenant_billing_profile');
CREATE POLICY platform_all ON saas.tenant_billing_profile FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

-- ---------------------------------------------------------------------------------------------------------------
-- Billing notices  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.billing_notice (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  kind          text        NOT NULL,
  ref_id        uuid,                                       -- invoice / transfer the notice is about
  to_masked     text,
  subject       text        NOT NULL,
  status        text        NOT NULL DEFAULT 'QUEUED',
  created_at    timestamptz NOT NULL DEFAULT now(),
  sent_at       timestamptz,
  error         text,
  CONSTRAINT billing_notice_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT billing_notice_status_ck CHECK (status IN ('QUEUED', 'SENT', 'FAILED', 'SKIPPED'))
);
COMMENT ON TABLE saas.billing_notice IS '[T] E-mails of the billing (invoice, dunning, trial, ownership) with their outcome.';
COMMENT ON COLUMN saas.billing_notice.kind IS 'pii:P0 INVOICE_ISSUED | DUNNING_* | TRIAL_* | PURGE_WARNING | OWNERSHIP_*';
COMMENT ON COLUMN saas.billing_notice.ref_id IS 'pii:P0';
COMMENT ON COLUMN saas.billing_notice.to_masked IS 'pii:P1 masked recipient (a***@acme.vn)';
COMMENT ON COLUMN saas.billing_notice.subject IS 'pii:P0';
COMMENT ON COLUMN saas.billing_notice.status IS 'pii:P0';
COMMENT ON COLUMN saas.billing_notice.sent_at IS 'pii:P0';
COMMENT ON COLUMN saas.billing_notice.error IS 'pii:P0';
CREATE INDEX billing_notice_kind_ix ON saas.billing_notice (tenant_id, kind, created_at);
CALL sys.enable_tenant_rls('saas.billing_notice');
CREATE POLICY platform_all ON saas.billing_notice FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE ON saas.tenant_billing_profile, saas.billing_notice TO yhrm_platform;
GRANT SELECT ON saas.tenant_billing_profile, saas.billing_notice TO yhrm_app_saas;
