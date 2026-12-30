-- rec (P2C Dev5, NFR-REC-007): a job-board posting the board refused is retried by the scheduler with backoff, and the
-- recruiter is told after the last attempt.
--
--   * rec.job_posting.next_retry_at   when the scheduler tries the board again; NULL = no automatic retry pending
--                                     (published, never failed, retries used up, or the opening no longer allows it).
--   * rec.job_posting.auto_retries    automatic retries since the recruiter last published by hand (a manual publish
--                                     resets it); attempts keeps counting every call to the board.
-- Expand only: two columns with defaults that need no rewrite, one partial index for the scheduler's scan.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.job_posting ADD COLUMN next_retry_at timestamptz;
ALTER TABLE rec.job_posting ADD COLUMN auto_retries int NOT NULL DEFAULT 0;
ALTER TABLE rec.job_posting
  ADD CONSTRAINT job_posting_retry_ck CHECK (next_retry_at IS NULL OR status = 'FAILED') NOT VALID;
ALTER TABLE rec.job_posting VALIDATE CONSTRAINT job_posting_retry_ck;
COMMENT ON COLUMN rec.job_posting.next_retry_at IS
  'pii:P0 next automatic retry of a FAILED board posting (NFR-REC-007); NULL when none is pending';
COMMENT ON COLUMN rec.job_posting.auto_retries IS
  'pii:P0 automatic retries since the last manual publish (NFR-REC-007)';

CREATE INDEX job_posting_retry_due_ix ON rec.job_posting (tenant_id, next_retry_at)
  WHERE next_retry_at IS NOT NULL;

-- the frequent selection run also retries postings: a tenant with a due retry runs even without interviews or offers
CREATE OR REPLACE FUNCTION rec.selection_job_tenants()
RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = rec, pg_temp
AS $$
  SELECT tenant_id FROM rec.interview
  UNION
  SELECT tenant_id FROM rec.offer
  UNION
  SELECT tenant_id FROM rec.assessment
  UNION
  SELECT tenant_id FROM rec.job_posting WHERE next_retry_at IS NOT NULL
$$;
COMMENT ON FUNCTION rec.selection_job_tenants() IS
  'Tenant ids with interviews, offers, assessments or due job-board posting retries, for the selection jobs (reminders, scorecard chase, offer and assessment expiry, posting retries); ids only.';
