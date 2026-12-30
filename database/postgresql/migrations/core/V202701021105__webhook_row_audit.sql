-- saas: row audit on the webhook subscriptions (BR-SAAS-058): register, change, pause, rotate and delete land in the
-- tenant's audit store; secret_enc is recorded as '<encrypted:changed>' only. Core location: audit.* does not exist
-- when the saas location runs (as V202701021005).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CALL audit.attach_row_audit('saas.webhook_subscription'::regclass);
