-- pay: applications of the Vietnamese starter template (BR-PAY-011, Payroll phase 2, Dev1).
--
--   * pay.starter_template_application  each time a tenant applied the template: template code and version, the
--                                       legal entity and chart of accounts of its GL mappings, the start date and what
--                                       was created or already there (codes only, no amounts). Applying is idempotent
--                                       (items are matched by code); this table is its history.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.starter_template_application (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  template_code      text NOT NULL,
  template_version   text NOT NULL,
  legal_entity_id    uuid,                                       -- soft core.legal_entity (GL mappings), null = none
  chart_of_accounts  text,
  valid_from         date NOT NULL,
  result             jsonb NOT NULL,
  applied_at         timestamptz NOT NULL DEFAULT now(),
  applied_by         uuid,
  CONSTRAINT starter_template_application_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT starter_template_application_coa_ck CHECK (chart_of_accounts IS NULL
    OR chart_of_accounts IN ('TT200','TT133')),
  CONSTRAINT starter_template_application_result_ck CHECK (jsonb_typeof(result) = 'object')
);
CREATE INDEX starter_template_application_ix ON pay.starter_template_application (tenant_id, applied_at);
COMMENT ON TABLE pay.starter_template_application IS
  'History of applying the Vietnamese payroll starter template (BR-PAY-011): created / existing items by code';
COMMENT ON COLUMN pay.starter_template_application.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.starter_template_application.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.starter_template_application.template_code IS 'pii:P0 template code (VN_STANDARD)';
COMMENT ON COLUMN pay.starter_template_application.template_version IS 'pii:P0 template version';
COMMENT ON COLUMN pay.starter_template_application.legal_entity_id IS 'pii:P0 legal entity of the GL mappings (soft)';
COMMENT ON COLUMN pay.starter_template_application.chart_of_accounts IS 'pii:P0 TT200 | TT133';
COMMENT ON COLUMN pay.starter_template_application.valid_from IS 'pii:P0 first day of the created versions';
COMMENT ON COLUMN pay.starter_template_application.result IS 'pii:P0 created / existing / warnings by code';
COMMENT ON COLUMN pay.starter_template_application.applied_at IS 'pii:P0';
COMMENT ON COLUMN pay.starter_template_application.applied_by IS 'pii:P1 user account';

CALL sys.enable_tenant_rls('pay.starter_template_application'::regclass);
GRANT SELECT, INSERT ON pay.starter_template_application TO yhrm_app_pay;
