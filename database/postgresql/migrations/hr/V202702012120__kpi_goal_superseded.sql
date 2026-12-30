-- hr (P2C Dev8, decision PPL-P2C-08): reopening the goals of an appraisal once progress check-ins exist.
--   * hr.kpi_goal.status          ACTIVE | SUPERSEDED: a goal with check-ins is never edited in place; when the
--                                 reopened goals change it, the row is SUPERSEDED (kept with its check-ins, read-only,
--                                 not scored, no weight needed) and a new ACTIVE row replaces it.
--   * hr.appraisal.goals_workflow_instance_id  the pending hr.APPRAISAL_GOALS approval, cancelled on a reopen.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.kpi_goal
  ADD COLUMN status            text NOT NULL DEFAULT 'ACTIVE',
  ADD COLUMN superseded_at     timestamptz,
  ADD COLUMN superseded_by     uuid,
  ADD COLUMN superseded_reason text;
ALTER TABLE hr.kpi_goal ADD CONSTRAINT kpi_goal_status_ck
  CHECK (status IN ('ACTIVE','SUPERSEDED') AND (status = 'ACTIVE' OR superseded_at IS NOT NULL)) NOT VALID;
ALTER TABLE hr.kpi_goal VALIDATE CONSTRAINT kpi_goal_status_ck;
CREATE INDEX kpi_goal_active_ix ON hr.kpi_goal (tenant_id, appraisal_id) WHERE status = 'ACTIVE' AND appraisal_id IS NOT NULL;
COMMENT ON COLUMN hr.kpi_goal.status IS 'pii:P0 ACTIVE | SUPERSEDED (PPL-P2C-08)';
COMMENT ON COLUMN hr.kpi_goal.superseded_at IS 'pii:P0 when the goal was replaced after a reopen';
COMMENT ON COLUMN hr.kpi_goal.superseded_by IS 'pii:P1 user account who replaced it';
COMMENT ON COLUMN hr.kpi_goal.superseded_reason IS 'pii:P1 the reason of the reopen';

ALTER TABLE hr.appraisal ADD COLUMN goals_workflow_instance_id uuid;
COMMENT ON COLUMN hr.appraisal.goals_workflow_instance_id IS 'pii:P0 pending hr.APPRAISAL_GOALS workflow (core, soft)';
ALTER TABLE hr.appraisal ADD COLUMN goals_reopen_reason text;
COMMENT ON COLUMN hr.appraisal.goals_reopen_reason IS 'pii:P1 reason of the last goal reopen (PPL-P2C-08)';
ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_goals_reopen_reason_ck
  CHECK (goals_reopen_reason IS NULL OR char_length(goals_reopen_reason) <= 500);
