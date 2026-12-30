-- hr (P2C Dev8, gap 2): a cancelled work suspension keeps why it was cancelled (BR-PPL-082). The API already took the
-- reason; it is now required and stored.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.work_suspension ADD COLUMN cancel_reason text;
ALTER TABLE hr.work_suspension ADD CONSTRAINT work_suspension_cancel_reason_ck
  CHECK (cancel_reason IS NULL OR length(cancel_reason) <= 2000) NOT VALID;
ALTER TABLE hr.work_suspension VALIDATE CONSTRAINT work_suspension_cancel_reason_ck;
COMMENT ON COLUMN hr.work_suspension.cancel_reason IS 'pii:P2 why the suspension was cancelled (free text)';
