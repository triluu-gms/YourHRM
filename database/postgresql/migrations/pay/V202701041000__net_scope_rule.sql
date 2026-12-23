-- pay: configurable net scope of the net-to-gross conversion (BR-PAY-021, Payroll phase 2, Dev1).
--
--   * pay.net_scope_rule  which components the agreed net of a NET employee guarantees, per pay group (pay_group_id)
--                         or tenant-wide (pay_group_id NULL), effective-dated [valid_from, valid_to). The base salary
--                         is always in the scope; the components listed are guaranteed net, every other earning is
--                         paid gross on top; OT is always gross and deductions never count. People's per-employee
--                         scope (projected to pay.ext_hr_salary.net_guaranteed_components) wins over a rule.
--                         Without a rule and without a per-employee scope the fixed Phase 1 scope (R2-19) applies,
--                         so nothing changes for existing tenants (golden packs unchanged).
-- Expand only: one new table. Configuration, no personal data.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.net_scope_rule (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  pay_group_id     uuid,                                         -- -> pay.pay_group (same schema); NULL = tenant-wide
  scope_key        uuid GENERATED ALWAYS AS
                     (coalesce(pay_group_id, '00000000-0000-0000-0000-000000000000'::uuid)) STORED,
  component_codes  text[] NOT NULL,
  note             text,
  valid_from       date NOT NULL,
  valid_to         date,                                         -- exclusive
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT net_scope_rule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT net_scope_rule_group_fk FOREIGN KEY (tenant_id, pay_group_id)
    REFERENCES pay.pay_group (tenant_id, id),
  CONSTRAINT net_scope_rule_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT net_scope_rule_codes_ck CHECK (cardinality(component_codes) <= 200),
  CONSTRAINT net_scope_rule_note_ck CHECK (note IS NULL OR length(note) <= 500),
  CONSTRAINT net_scope_rule_ex EXCLUDE USING gist (tenant_id WITH =, scope_key WITH =, valid_during WITH &&)
);
CREATE INDEX net_scope_rule_group_ix ON pay.net_scope_rule (tenant_id, pay_group_id);
COMMENT ON TABLE pay.net_scope_rule IS
  'Net scope of NET employees per pay group or tenant-wide (BR-PAY-021), effective-dated; default = fixed P1 scope';
COMMENT ON COLUMN pay.net_scope_rule.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.net_scope_rule.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.net_scope_rule.pay_group_id IS 'pii:P0 pay group, NULL = every pay group of the tenant';
COMMENT ON COLUMN pay.net_scope_rule.scope_key IS 'pii:P0 generated: pay group or the nil uuid (tenant-wide)';
COMMENT ON COLUMN pay.net_scope_rule.component_codes IS 'pii:P0 pay component codes guaranteed net';
COMMENT ON COLUMN pay.net_scope_rule.note IS 'pii:P0 free note of C&B';
COMMENT ON COLUMN pay.net_scope_rule.valid_from IS 'pii:P0 first day';
COMMENT ON COLUMN pay.net_scope_rule.valid_to IS 'pii:P0 first day no longer valid (exclusive), null open';
COMMENT ON COLUMN pay.net_scope_rule.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN pay.net_scope_rule.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.net_scope_rule.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.net_scope_rule.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.net_scope_rule.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.net_scope_rule.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.net_scope_rule'::regclass);
CALL audit.attach_row_audit('pay.net_scope_rule'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.net_scope_rule TO yhrm_app_pay;
