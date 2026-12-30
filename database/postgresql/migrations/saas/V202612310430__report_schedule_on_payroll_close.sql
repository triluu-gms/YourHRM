-- saas: scheduled reports triggered when payroll is closed (BR-SAAS-048, D-dev2-16).
--   frequency ON_PAYROLL_CLOSE: no time slot (next_run_at stays NULL); the consumer saas.ReportScheduleOnPayrollClose
--   of pay.PayrollRunStatusChanged queues the schedule's export (as its owner, after the same owner check as a timed
--   run) when a run of the schedule's legal entity reaches the closing status (APPROVED for now, BA to confirm;
--   yhrm.saas.reporting.payroll-close-statuses). legal_entity_id: core.legal_entity (soft, no cross-schema FK).
--   SFTP delivery waits for Dev4's integration hub (an IntegrationConnector), not done here.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.report_schedule ADD COLUMN legal_entity_id uuid;
COMMENT ON COLUMN saas.report_schedule.legal_entity_id IS
  'pii:P0 core.legal_entity (soft) whose payroll close triggers an ON_PAYROLL_CLOSE schedule';

ALTER TABLE saas.report_schedule DROP CONSTRAINT report_schedule_frequency_ck;
ALTER TABLE saas.report_schedule ADD CONSTRAINT report_schedule_frequency_ck CHECK (
       (frequency = 'DAILY'   AND day_of_week IS NULL AND day_of_month IS NULL)
    OR (frequency = 'WEEKLY'  AND day_of_week BETWEEN 1 AND 7 AND day_of_month IS NULL)
    OR (frequency = 'MONTHLY' AND day_of_month BETWEEN 1 AND 28 AND day_of_week IS NULL)
    OR (frequency = 'ON_PAYROLL_CLOSE' AND day_of_week IS NULL AND day_of_month IS NULL
        AND legal_entity_id IS NOT NULL AND next_run_at IS NULL));
COMMENT ON COLUMN saas.report_schedule.frequency IS
  'pii:P0 DAILY | WEEKLY | MONTHLY (Vietnam time) | ON_PAYROLL_CLOSE (legal_entity_id, event-driven)';

CREATE INDEX report_schedule_payroll_close_ix ON saas.report_schedule (tenant_id, legal_entity_id)
  WHERE frequency = 'ON_PAYROLL_CLOSE' AND active;
