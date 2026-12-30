-- hr (P2C Dev8, decision PPL-P2C-07 item 8): a PASS recorded after the last probation day (the employee kept working)
-- needs its reason, kept on the contract next to the result (and in the audit log). A late FAIL is refused.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.contract ADD COLUMN probation_result_late_reason text;
ALTER TABLE hr.contract ADD CONSTRAINT contract_probation_late_reason_ck
  CHECK (probation_result_late_reason IS NULL OR char_length(probation_result_late_reason) <= 500) NOT VALID;
ALTER TABLE hr.contract VALIDATE CONSTRAINT contract_probation_late_reason_ck;
COMMENT ON COLUMN hr.contract.probation_result_late_reason IS 'pii:P1 reason of a probation PASS recorded after the probation end (PPL-P2C-07)';
