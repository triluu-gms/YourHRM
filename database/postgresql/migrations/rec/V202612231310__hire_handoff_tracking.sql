-- rec (Dev4, BR-REC-050..054, NFR-REC-005): tracking columns of rec.hire_handoff the frozen baseline lacks.
--   legal_entity_id / org_unit_id: the employer and the requisition's org unit of the hire, for the Core data scope
--     of the retry dashboard (BR-REC-011) and the event envelope;
--   start_date: the planned start (accepted offer, then people.StartDateChanged / rec.HireAmended);
--   started_on: the day People reported the employee started (people.EmployeeHired, not a preview) — anchor of the
--     DAYS_AFTER_START referral condition (BR-REC-057) and of R-13 quality of hire;
--   resend_count: how often a recruiter re-sent the same hire_id from the retry dashboard (NFR-REC-005).
-- Nullable / defaulted columns only (expand step, DESIGN §12).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.hire_handoff
  ADD COLUMN legal_entity_id uuid,
  ADD COLUMN org_unit_id     uuid,
  ADD COLUMN start_date      date,
  ADD COLUMN started_on      date,
  ADD COLUMN resend_count    int NOT NULL DEFAULT 0;

COMMENT ON COLUMN rec.hire_handoff.legal_entity_id IS 'pii:P0 -> core.legal_entity (soft): employer of the hire';
COMMENT ON COLUMN rec.hire_handoff.org_unit_id IS 'pii:P0 -> core.org_unit (soft): requisition org unit (data scope)';
COMMENT ON COLUMN rec.hire_handoff.start_date IS 'pii:P1 planned start date (offer, StartDateChanged, HireAmended)';
COMMENT ON COLUMN rec.hire_handoff.started_on IS 'pii:P1 actual start reported by People (people.EmployeeHired)';
COMMENT ON COLUMN rec.hire_handoff.resend_count IS 'pii:P0 re-sends of the same hire_id (retry dashboard)';
