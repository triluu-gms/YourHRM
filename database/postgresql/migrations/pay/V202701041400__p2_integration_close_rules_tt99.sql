-- pay: Payroll phase 2 integration (decisions PAY-P2-30 and the close rules of the P2 run findings).
--
--   * pay.close_block_rule.rule_code   the run findings added by the P2 decisions become close rules (BR-PAY-080):
--                                      FX_DEFAULT_POLICY (PAY-P2-02), PIT_RETRO_ORIGIN_PARAMS_MISSING (PAY-P2-19),
--                                      BANK_ACCOUNTS_ABOVE_LIMIT (PAY-P2-25), RETRO_PAID_ON_REVERSED_ORIGIN (PAY-P2-35).
--                                      No row = OFF, so nothing changes for a tenant until it turns one on.
--   * pay.gl_mapping.chart_of_accounts default TT99 for new mappings (PAY-P2-30); existing rows are kept.
-- Expand only: the CHECK is widened (dropped and re-added NOT VALID: the new one accepts every old value) and
-- validated in V202701041401 in a transaction of its own; a column default is a catalogue change only.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.close_block_rule DROP CONSTRAINT close_block_rule_code_ck;
ALTER TABLE pay.close_block_rule ADD CONSTRAINT close_block_rule_code_ck CHECK (rule_code IN ('BANK_FILE_MISSING',
  'GL_NOT_EXPORTED','SI_DECLARATION_MISSING','PIT_DECLARATION_MISSING','PAYSLIPS_NOT_PUBLISHED','UNRESOLVED_EXCEPTIONS',
  'VARIANCE_ABOVE_THRESHOLD','BANK_ACCOUNT_MISSING','FX_DEFAULT_POLICY','PIT_RETRO_ORIGIN_PARAMS_MISSING',
  'BANK_ACCOUNTS_ABOVE_LIMIT','RETRO_PAID_ON_REVERSED_ORIGIN')) NOT VALID;

ALTER TABLE pay.gl_mapping ALTER COLUMN chart_of_accounts SET DEFAULT 'TT99';
COMMENT ON COLUMN pay.gl_mapping.chart_of_accounts IS 'pii:P0 TT99 (default, PAY-P2-30) | TT200 | TT133 | OTHER';
