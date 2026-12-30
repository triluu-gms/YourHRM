-- hr (P2C round 2, R2-Dev4, decision PPL-P2C-09): HR closes the review flag of a hand-off (Recruitment amended or
-- withdrew the hire after it was processed) with a mandatory note of what was done (1..500 characters, also audited
-- as RESOLVE_HIRE_HANDOFF_REVIEW). The last resolution is kept on the hand-off.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.hire_handoff ADD COLUMN review_resolution text;
ALTER TABLE hr.hire_handoff ADD COLUMN review_resolved_at timestamptz;
ALTER TABLE hr.hire_handoff ADD COLUMN review_resolved_by uuid;
ALTER TABLE hr.hire_handoff ADD CONSTRAINT hire_handoff_review_resolution_ck
  CHECK (review_resolution IS NULL OR char_length(review_resolution) BETWEEN 1 AND 500) NOT VALID;
ALTER TABLE hr.hire_handoff VALIDATE CONSTRAINT hire_handoff_review_resolution_ck;
COMMENT ON COLUMN hr.hire_handoff.review_resolution IS 'pii:P1 HR note closing the review flag (PPL-P2C-09)';
COMMENT ON COLUMN hr.hire_handoff.review_resolved_at IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.review_resolved_by IS 'pii:P1 core.user_account id (soft reference)';
