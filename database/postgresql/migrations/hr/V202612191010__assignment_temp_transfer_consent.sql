-- hr: a temporary transfer keeps the employee's written consent (BR-PPL-035, Labour Code art. 29).
-- Until now the consent document id lived only in the job-change request payload (the PROPOSAL row's
-- correction_reason JSON), so the applied TEMP_TRANSFER version did not carry it and it could not be queried.
--   * consent_document_id -> core.document (soft, no cross-schema FK); type HR_TEMP_TRANSFER_CONSENT,
--                            owned by the employment (hr.employment); the service checks type, owner and status.
--                            Only a TEMP_TRANSFER version may carry it.
-- Expand only: the column is nullable. Existing applied versions are not back-filled (hr.assignment is
-- bi-temporal, sys.tg_bitemporal_guard forbids the UPDATE); the service still falls back to the request payload
-- for them.
SET lock_timeout = '3s';

ALTER TABLE hr.assignment
  ADD COLUMN IF NOT EXISTS consent_document_id uuid;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.assignment'::regclass AND conname = 'assignment_consent_type_ck') THEN
    ALTER TABLE hr.assignment ADD CONSTRAINT assignment_consent_type_ck
      CHECK (consent_document_id IS NULL OR assignment_type = 'TEMP_TRANSFER') NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.assignment VALIDATE CONSTRAINT assignment_consent_type_ck;

COMMENT ON COLUMN hr.assignment.consent_document_id IS
  'pii:P1 -> core.document (soft); the employee''s written consent to a temporary transfer over the yearly limit (BR-PPL-035, art. 29)';
