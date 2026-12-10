-- hr: the contract is the source of the probation pay (BR-PPL-051, BR-PAY-022/024; review 2026-12-07 §4 Q1,
-- decision-log P21-01).
--   * hr.salary_record.auto_origin         why People wrote this version itself, without a user request:
--         PROBATION_PAY  the version was aligned to the probation pay % of the signed contract
--         PROBATION_END  the version starts the day after the probation ends and carries no probation % (100 %)
--   * hr.salary_record.origin_contract_id  the contract whose probation produced the version (same schema FK)
--   * hr.contract.probation_ended_on       last probation day when the employer confirmed the probation early
--         (PASS recorded before the agreed end); NULL = the probation runs to its agreed end
-- Expand only: every column is nullable; rows written by users keep auto_origin NULL. The bi-temporal guard
-- (sys.tg_bitemporal_guard) makes both salary columns immutable once inserted, like every business column.
SET lock_timeout = '3s';

ALTER TABLE hr.salary_record
  ADD COLUMN IF NOT EXISTS auto_origin        text,
  ADD COLUMN IF NOT EXISTS origin_contract_id uuid;

ALTER TABLE hr.contract
  ADD COLUMN IF NOT EXISTS probation_ended_on date;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.salary_record'::regclass AND conname = 'salary_record_auto_origin_ck') THEN
    ALTER TABLE hr.salary_record ADD CONSTRAINT salary_record_auto_origin_ck CHECK (
      (auto_origin IS NULL OR auto_origin IN ('PROBATION_PAY','PROBATION_END'))
      AND (auto_origin IS NULL OR origin_contract_id IS NOT NULL)
      AND (auto_origin <> 'PROBATION_END' OR probation_pct IS NULL)) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.salary_record'::regclass AND conname = 'salary_record_origin_contract_fk') THEN
    ALTER TABLE hr.salary_record ADD CONSTRAINT salary_record_origin_contract_fk
      FOREIGN KEY (tenant_id, origin_contract_id) REFERENCES hr.contract (tenant_id, id) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.contract'::regclass AND conname = 'contract_probation_ended_on_ck') THEN
    ALTER TABLE hr.contract ADD CONSTRAINT contract_probation_ended_on_ck CHECK (
      probation_ended_on IS NULL OR (probation_ended_on >= start_date AND probation_result = 'PASS')) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.salary_record VALIDATE CONSTRAINT salary_record_auto_origin_ck;
ALTER TABLE hr.salary_record VALIDATE CONSTRAINT salary_record_origin_contract_fk;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_probation_ended_on_ck;

COMMENT ON COLUMN hr.salary_record.auto_origin IS
  'pii:P1 PROBATION_PAY | PROBATION_END when People wrote the version from the contract''s probation (BR-PPL-051); NULL = user request / import';
COMMENT ON COLUMN hr.salary_record.origin_contract_id IS
  'pii:P1 -> hr.contract whose probation produced the version (auto_origin set)';
COMMENT ON COLUMN hr.contract.probation_ended_on IS
  'pii:P1 last probation day when the employer confirmed the probation early (PASS before the agreed end); NULL = agreed end';
