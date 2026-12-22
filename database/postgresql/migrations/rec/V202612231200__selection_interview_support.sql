-- rec (Dev3, selection slice): what the interview / scorecard / offer jobs need on top of the 006_rec baseline
-- (BRD 05 §4.6/4.7, BR-REC-034/035/037/046).
--
--   * rec.interview.reminders_sent   reminder offsets (minutes before the start) already sent for this slot, e.g.
--                                    [1440, 60] (BR-REC-035). A reschedule is a new row, so its reminders start over.
--   * rec.interview.proposed_slots   slots offered for this interview while it is PROPOSED (BR-REC-034, S):
--                                    [{"start":"..Z","end":"..Z"}]. No personal data.
--   * rec.interview.completed_at     when the interview was marked held (R-08 interviewer activity).
--   * rec.interview_panel.chase_count / last_chased_at
--                                    overdue-scorecard chasing per panelist (BR-REC-037, R-08 SLA compliance).
--   * rec.selection_job_tenants()    SECURITY DEFINER: the tenant ids with interviews or offers, for the reminder,
--                                    chase and offer-expiry jobs (ids only, like att.job_tenants()).
-- Expand only: defaulted / nullable columns and one function.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.interview
  ADD COLUMN reminders_sent jsonb NOT NULL DEFAULT '[]'::jsonb,
  ADD COLUMN proposed_slots jsonb NOT NULL DEFAULT '[]'::jsonb,
  ADD COLUMN completed_at   timestamptz;
ALTER TABLE rec.interview
  ADD CONSTRAINT interview_reminders_ck CHECK (jsonb_typeof(reminders_sent) = 'array') NOT VALID,
  ADD CONSTRAINT interview_slots_ck CHECK (jsonb_typeof(proposed_slots) = 'array') NOT VALID;
ALTER TABLE rec.interview VALIDATE CONSTRAINT interview_reminders_ck;
ALTER TABLE rec.interview VALIDATE CONSTRAINT interview_slots_ck;
COMMENT ON COLUMN rec.interview.reminders_sent IS 'pii:P1 reminder offsets in minutes already sent for this slot (BR-REC-035)';
COMMENT ON COLUMN rec.interview.proposed_slots IS 'pii:P1 slots offered while PROPOSED (BR-REC-034), [{"start","end"}] UTC';
COMMENT ON COLUMN rec.interview.completed_at IS 'pii:P1 when the interview was marked held';

ALTER TABLE rec.interview_panel
  ADD COLUMN chase_count    smallint NOT NULL DEFAULT 0,
  ADD COLUMN last_chased_at timestamptz;
COMMENT ON COLUMN rec.interview_panel.chase_count IS 'pii:P1 overdue-scorecard reminders sent to this panelist (BR-REC-037)';
COMMENT ON COLUMN rec.interview_panel.last_chased_at IS 'pii:P1 last overdue-scorecard reminder (BR-REC-037)';

CREATE OR REPLACE FUNCTION rec.selection_job_tenants()
RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = rec, pg_temp
AS $$
  SELECT tenant_id FROM rec.interview
  UNION
  SELECT tenant_id FROM rec.offer
  UNION
  SELECT tenant_id FROM rec.assessment
$$;
REVOKE EXECUTE ON FUNCTION rec.selection_job_tenants() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION rec.selection_job_tenants() TO yhrm_app_rec;
COMMENT ON FUNCTION rec.selection_job_tenants() IS
  'Tenant ids with interviews, offers or assessments, for the selection jobs (reminders, scorecard chase, offer and assessment expiry); ids only.';
