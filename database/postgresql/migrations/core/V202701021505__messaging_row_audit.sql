-- saas: row audit on the messaging channel settings (BR-SAAS-066: channel, sender and credential changes are audited;
-- credentials_enc is recorded as '<encrypted:changed>' only). Core location: audit.* does not exist when the saas
-- location runs (as V202701021205).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CALL audit.attach_row_audit('saas.messaging_channel'::regclass);
