-- saas: row audit on the integration hub connections (BR-SAAS-068: configuration and credential changes are
-- audited; credentials_enc is recorded as '<encrypted:changed>' only). Core location: audit.* does not exist when
-- the saas location runs (as V202701021005).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CALL audit.attach_row_audit('saas.integration_connection'::regclass);
