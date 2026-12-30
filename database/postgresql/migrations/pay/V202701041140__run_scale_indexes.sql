-- pay: indexes for large tenants (NFR-PAY-013: 50 legal entities x 10,000 employees each; Payroll phase 2, Dev2).
-- Plain in-transaction CREATE INDEX: CONCURRENTLY cannot finish inside the Flyway runner (it waits on the runner's
-- own lock session, see saas/V202612081600), and the tables are still small before the payroll phase-2 go-live.
--   * payroll_run_reverses_ix  the reversal of a run (BR-PAY-079) and "is this run reversed" lookups
--   * run_employee_flagged_ix  the employees of a run with a finding (exception report, close blockers BR-PAY-080):
--                              a 10k-employee run reads only its flagged rows
--   * gl_journal_run_ix        the GL journal of a run (close blocker GL_NOT_EXPORTED, GL export per run)
SET lock_timeout = '3s';
SET statement_timeout = '120s';

-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS payroll_run_reverses_ix ON pay.payroll_run (tenant_id, reverses_run_id)
  WHERE reverses_run_id IS NOT NULL;
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS run_employee_flagged_ix ON pay.run_employee (tenant_id, run_id)
  WHERE status IN ('WARNING','EXCEPTION','ERROR');
-- squawk-ignore require-concurrent-index-creation
CREATE INDEX IF NOT EXISTS gl_journal_run_ix ON pay.gl_journal (tenant_id, run_id);
