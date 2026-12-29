-- pay: chart of accounts TT99/2025 (BR-PAY-011, decision PAY-P2-05, Payroll phase 2, Dev1).
--
--   * pay.gl_mapping.chart_of_accounts                 TT99 added beside TT200 / TT133 / OTHER (TT99/2025 replaces
--                                                      TT200 from fiscal year 2026). Existing mappings are kept.
--   * pay.starter_template_application.chart_of_accounts TT99 added; the template defaults to TT99.
-- Account numbers of every chart are [verify-legal] (accountant to confirm).
-- Expand only: the CHECKs are widened (dropped and re-added NOT VALID: the new one accepts every old value) and
-- validated in V202701041042 in a transaction of their own; the column default of gl_mapping stays.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.gl_mapping DROP CONSTRAINT gl_mapping_coa_ck;
ALTER TABLE pay.gl_mapping ADD CONSTRAINT gl_mapping_coa_ck
  CHECK (chart_of_accounts IN ('TT99','TT200','TT133','OTHER')) NOT VALID;

-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.starter_template_application DROP CONSTRAINT starter_template_application_coa_ck;
ALTER TABLE pay.starter_template_application ADD CONSTRAINT starter_template_application_coa_ck
  CHECK (chart_of_accounts IS NULL OR chart_of_accounts IN ('TT99','TT200','TT133')) NOT VALID;

COMMENT ON COLUMN pay.starter_template_application.chart_of_accounts IS 'pii:P0 TT99 | TT200 | TT133';
