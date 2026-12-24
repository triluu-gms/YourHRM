-- pay: whether a foreign-currency conversion used the default exchange-rate policy (BR-PAY-013, decision PAY-P2-02,
-- Payroll phase 2, Dev1).
--
--   * pay.fx_conversion.default_policy  true = the legal entity had no pay.fx_policy in force, so the default
--                                       (BANK_BUY on the pay date) was used; the run then shows the WARN exception
--                                       FX_DEFAULT_POLICY for the employee. Never blocks the run.
-- Expand only: one new column with a constant default.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE pay.fx_conversion ADD COLUMN default_policy boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN pay.fx_conversion.default_policy IS
  'pii:P0 true = no fx_policy in force: the default BANK_BUY on the pay date was used (PAY-P2-02)';
