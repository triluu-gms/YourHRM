-- pay: configurable blockers of the payroll close (BR-PAY-080, Payroll phase 2, Dev2).
--
--   * pay.close_block_rule   the tenant's level per close rule (OFF / WARN / BLOCK), tenant-wide (legal_entity_id
--                            NULL) or for one legal entity (wins over the tenant row), with a tolerance (max_count:
--                            the rule fires above it). Rules: the bank file, the GL journal, the SI declaration and
--                            the PIT return of the run not produced, payslips not published, and on the run's
--                            employees: unresolved exceptions, a net variance above the threshold, no bank account.
--                            No row = the rule is OFF (P1 behaviour: closing a PAID run is never blocked).
--   * pay.close_block_check  append-only log of every close attempt of a run: the findings (codes, counts, levels;
--                            no amount, no personal data) and the outcome PASSED / WARNED / BLOCKED.
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.close_block_rule (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid,                                    -- soft core; NULL = every legal entity of the tenant
  rule_code        text NOT NULL,
  level            text NOT NULL,                           -- OFF | WARN | BLOCK
  max_count        int NOT NULL DEFAULT 0,                  -- tolerance: fires when the count is above it
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT close_block_rule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT close_block_rule_uq UNIQUE NULLS NOT DISTINCT (tenant_id, legal_entity_id, rule_code),
  CONSTRAINT close_block_rule_code_ck CHECK (rule_code IN ('BANK_FILE_MISSING','GL_NOT_EXPORTED',
    'SI_DECLARATION_MISSING','PIT_DECLARATION_MISSING','PAYSLIPS_NOT_PUBLISHED','UNRESOLVED_EXCEPTIONS',
    'VARIANCE_ABOVE_THRESHOLD','BANK_ACCOUNT_MISSING')),
  CONSTRAINT close_block_rule_level_ck CHECK (level IN ('OFF','WARN','BLOCK')),
  CONSTRAINT close_block_rule_max_ck CHECK (max_count >= 0)
);
COMMENT ON TABLE pay.close_block_rule IS
  'BR-PAY-080: level (OFF / WARN / BLOCK) of each payroll close rule, tenant-wide or per legal entity; no row = OFF';
COMMENT ON COLUMN pay.close_block_rule.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.close_block_rule.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.close_block_rule.legal_entity_id IS 'pii:P0 legal entity (soft reference); NULL = tenant-wide';
COMMENT ON COLUMN pay.close_block_rule.rule_code IS 'pii:P0 close rule';
COMMENT ON COLUMN pay.close_block_rule.level IS 'pii:P0 OFF | WARN | BLOCK';
COMMENT ON COLUMN pay.close_block_rule.max_count IS 'pii:P0 tolerance (count above which the rule fires)';
COMMENT ON COLUMN pay.close_block_rule.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.close_block_rule.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.close_block_rule.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.close_block_rule.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.close_block_rule.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.close_block_rule.version IS 'pii:P0 optimistic lock';

CREATE TABLE pay.close_block_check (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  run_id           uuid NOT NULL,                           -- soft: written in its own transaction while
                                                            -- the close holds the run row (no FK key-share lock)
  legal_entity_id  uuid NOT NULL,                           -- soft core (data scope)
  outcome          text NOT NULL,                           -- PASSED | WARNED | BLOCKED
  findings         jsonb NOT NULL,                          -- [{"code","level","count","maxCount"}]
  checked_at       timestamptz NOT NULL DEFAULT now(),
  checked_by       uuid,
  CONSTRAINT close_block_check_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT close_block_check_outcome_ck CHECK (outcome IN ('PASSED','WARNED','BLOCKED')),
  CONSTRAINT close_block_check_findings_ck CHECK (jsonb_typeof(findings) = 'array')
);
CREATE INDEX close_block_check_run_ix ON pay.close_block_check (tenant_id, run_id, checked_at);
COMMENT ON TABLE pay.close_block_check IS 'BR-PAY-080: close attempts of a run and their findings; append-only';
COMMENT ON COLUMN pay.close_block_check.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.close_block_check.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.close_block_check.run_id IS 'pii:P0 the payroll run';
COMMENT ON COLUMN pay.close_block_check.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.close_block_check.outcome IS 'pii:P0 PASSED | WARNED | BLOCKED';
COMMENT ON COLUMN pay.close_block_check.findings IS 'pii:P0 rule codes, levels and counts only';
COMMENT ON COLUMN pay.close_block_check.checked_at IS 'pii:P0';
COMMENT ON COLUMN pay.close_block_check.checked_by IS 'pii:P1 user account';

CREATE OR REPLACE FUNCTION pay.tg_close_block_check_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                            -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'pay.close_block_check is append-only (BR-PAY-080)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_close_block_check_guard BEFORE UPDATE OR DELETE ON pay.close_block_check
  FOR EACH ROW EXECUTE FUNCTION pay.tg_close_block_check_guard();

CALL sys.enable_tenant_rls('pay.close_block_rule'::regclass);
CALL sys.attach_touch_trigger('pay.close_block_rule'::regclass);
CALL audit.attach_row_audit('pay.close_block_rule'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.close_block_rule TO yhrm_app_pay;

CALL sys.enable_tenant_rls('pay.close_block_check'::regclass);
GRANT SELECT, INSERT ON pay.close_block_check TO yhrm_app_pay;
