-- hr (P2C round 2, R2-Dev4, decision PPL-P2C-10): an INTERNAL_TRANSFER hand-off is applied by HR as a job change of
-- the existing employment (prefilled from the hand-off). While that job change waits for its approval the hand-off
-- stays RECEIVED and remembers the request; once applied the hand-off becomes PROCESSED (people.HireHandoffProcessed
-- ACCEPTED with the assignment id), once rejected the request is cleared so HR can try again or reject the hand-off.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.hire_handoff ADD COLUMN transfer_request_id uuid;
ALTER TABLE hr.hire_handoff ADD COLUMN assignment_id uuid;
COMMENT ON COLUMN hr.hire_handoff.transfer_request_id IS 'pii:P0 pending job-change proposal (hr.assignment id) of an internal transfer (PPL-P2C-10)';
COMMENT ON COLUMN hr.hire_handoff.assignment_id IS 'pii:P0 assignment version created by the internal transfer (PPL-P2C-10)';
