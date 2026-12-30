-- rec (Dev4, R-13 quality of hire, BR-REC-057): People's outcomes of a hire kept on rec.hire_handoff so the
-- quality-of-hire report (probation pass rate, 6/12-month retention by source / recruiter) needs no People read:
--   probation_result / probation_result_on: people.ProbationCompleted (PASS | FAIL);
--   terminated_on: people.EmployeeTerminated of the hired employment.
-- Nullable columns only (expand step, DESIGN §12).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.hire_handoff
  ADD COLUMN probation_result    text,
  ADD COLUMN probation_result_on date,
  ADD COLUMN terminated_on       date;

ALTER TABLE rec.hire_handoff
  ADD CONSTRAINT hire_handoff_probation_result_ck CHECK (probation_result IN ('PASS','FAIL')) NOT VALID;
ALTER TABLE rec.hire_handoff VALIDATE CONSTRAINT hire_handoff_probation_result_ck;

COMMENT ON COLUMN rec.hire_handoff.probation_result IS 'pii:P1 probation result reported by People (PASS | FAIL)';
COMMENT ON COLUMN rec.hire_handoff.probation_result_on IS 'pii:P1 date of the probation result';
COMMENT ON COLUMN rec.hire_handoff.terminated_on IS 'pii:P1 termination date of the hired employment (People)';
