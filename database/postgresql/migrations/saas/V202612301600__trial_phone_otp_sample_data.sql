-- saas: trial sign-up phone code and sample data (BR-SAAS-004, PM D-dev1-15/16).
--   * signup_request.phone_verified + status PENDING_PHONE_OTP: the phone code step after the e-mail code, behind the
--     flag yhrm.saas.signup.phone-otp (off until the SMS channel exists); the phone number is cleared when the
--     sign-up is rejected or expires.
--   * trial_tenant.sample_batch_id / sample_status: the sample data asked for at sign-up, loaded in the background by
--     the modules' saas.api.TrialSampleData providers and removable by the Tenant Owner.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.signup_request ADD COLUMN phone_verified boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN saas.signup_request.phone_verified IS 'pii:P0 the phone code was confirmed';
ALTER TABLE saas.signup_request DROP CONSTRAINT signup_request_status_ck;
ALTER TABLE saas.signup_request ADD CONSTRAINT signup_request_status_ck
  CHECK (status IN ('PENDING_OTP', 'PENDING_PHONE_OTP', 'REVIEW', 'PROVISIONED', 'REJECTED', 'EXPIRED', 'FAILED'));
COMMENT ON COLUMN saas.signup_request.status IS
  'pii:P0 PENDING_OTP | PENDING_PHONE_OTP | REVIEW | PROVISIONED | REJECTED | EXPIRED | FAILED';

ALTER TABLE saas.trial_tenant ADD COLUMN sample_batch_id uuid;
ALTER TABLE saas.trial_tenant ADD COLUMN sample_status text NOT NULL DEFAULT 'NONE';
ALTER TABLE saas.trial_tenant ADD CONSTRAINT trial_tenant_sample_ck
  CHECK (sample_status IN ('NONE', 'LOADING', 'LOADED', 'PARTIAL', 'FAILED', 'UNAVAILABLE', 'REMOVED'));
COMMENT ON COLUMN saas.trial_tenant.sample_batch_id IS 'pii:P0 batch the sample data rows carry';
COMMENT ON COLUMN saas.trial_tenant.sample_status IS
  'pii:P0 NONE | LOADING | LOADED | PARTIAL | FAILED | UNAVAILABLE (no provider) | REMOVED';
