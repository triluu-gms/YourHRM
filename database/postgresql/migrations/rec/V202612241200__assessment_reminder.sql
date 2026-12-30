-- rec (Dev3, round 2, D-rec-dev3-08; BR-REC-038): the candidate is reminded once, N hours before an assessment
-- deadline (tenant setting rec.assessment_reminder_hours, default 24), by the selection job.
--
--   * rec.assessment.reminder_sent_at   when the deadline reminder was sent; NULL = not yet. Set once, so a reminder
--                                       is never sent twice for the same assessment.
-- Expand only: one nullable column.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.assessment ADD COLUMN reminder_sent_at timestamptz;
COMMENT ON COLUMN rec.assessment.reminder_sent_at IS
  'pii:P1 when the candidate was reminded of the deadline (BR-REC-038, D-rec-dev3-08); NULL = not yet';
