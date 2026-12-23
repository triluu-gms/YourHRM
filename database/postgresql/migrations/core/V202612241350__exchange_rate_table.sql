-- core: exchange-rate table (BR-CORE-088, P-26, Dev4 core-p2).
--  * rate: the baseline used sys.rate = numeric(12,8), at most 9999.99999999, which cannot hold VND per USD (~25,000):
--    widened to numeric(20,8) for this column only (the domain stays for percentage rates elsewhere).
--  * checks: known rate type, positive rate, two different currencies; bookkeeping columns; lookup index.
--  * tenant rows are row-audited (manual entry and import).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE core.exchange_rate ALTER COLUMN rate TYPE numeric(20,8);
ALTER TABLE core.exchange_rate
  ADD COLUMN IF NOT EXISTS note        text,
  ADD COLUMN IF NOT EXISTS created_by  uuid,
  ADD COLUMN IF NOT EXISTS updated_at  timestamptz NOT NULL DEFAULT now(),
  ADD COLUMN IF NOT EXISTS updated_by  uuid;

ALTER TABLE core.exchange_rate DROP CONSTRAINT IF EXISTS exchange_rate_type_ck;
ALTER TABLE core.exchange_rate ADD CONSTRAINT exchange_rate_type_ck
  CHECK (rate_type IN ('SBV_CENTRAL','BANK_BUY','BANK_SELL','BANK_TRANSFER'));
ALTER TABLE core.exchange_rate DROP CONSTRAINT IF EXISTS exchange_rate_positive_ck;
ALTER TABLE core.exchange_rate ADD CONSTRAINT exchange_rate_positive_ck CHECK (rate > 0);
ALTER TABLE core.exchange_rate DROP CONSTRAINT IF EXISTS exchange_rate_pair_ck;
ALTER TABLE core.exchange_rate ADD CONSTRAINT exchange_rate_pair_ck CHECK (from_currency <> to_currency);

CREATE INDEX IF NOT EXISTS exchange_rate_lookup_ix
  ON core.exchange_rate (from_currency, to_currency, rate_type, rate_date DESC);
COMMENT ON TABLE core.exchange_rate IS
  '[P2] BR-CORE-088: exchange rates; sentinel tenant = reference rates, tenant rows shadow them on the same date (R2-11).';

CALL audit.attach_row_audit('core.exchange_rate');

-- Reference rates (sentinel tenant) have no writer yet: the platform release job / SBV feed that will load them must
-- also get a platform_global policy like core.code_value (V202612211100) and an audit path for sentinel rows.
-- CORE-INTEGRATE: SaaS integration hub (SBV / bank rate feed), not in this round.
