-- pay: reports of the scheduled payroll jobs besides the nightly one (review 2026-12-07 X4).
--   PAYSLIP_PUBLISH  hourly publication of the payslips that are due (BR-PAY-101, US-PAY-094; PayslipJobs.publishDue)
--   RESIDENCY_CHECK  monthly 183-day residency check of every legal entity (BR-PAY-065, US-PAY-077)
-- Both run per tenant from PayrollJobScheduling until the SaaS job scheduler exists. Only the allowed job codes of
-- pay.job_report change: the table stays append-only, codes / ids / counts only.
SET lock_timeout = '3s';

ALTER TABLE pay.job_report DROP CONSTRAINT IF EXISTS job_report_code_ck;
ALTER TABLE pay.job_report ADD CONSTRAINT job_report_code_ck
  CHECK (job_code IN ('NIGHTLY','PAYSLIP_PUBLISH','RESIDENCY_CHECK')) NOT VALID;
ALTER TABLE pay.job_report VALIDATE CONSTRAINT job_report_code_ck;

COMMENT ON COLUMN pay.job_report.job_code IS
  'pii:P1 NIGHTLY | PAYSLIP_PUBLISH (hourly, BR-PAY-101) | RESIDENCY_CHECK (monthly, BR-PAY-065)';
