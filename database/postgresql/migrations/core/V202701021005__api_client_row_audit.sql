-- saas: row audit on the API clients (BR-SAAS-056 "audit"): create, change, rotate and revoke land in the tenant's
-- audit store. The secret hashes are named *_bidx, so audit.tg_row_audit records them as '<encrypted:changed>' only.
-- In the core location because audit.* does not exist when the saas location runs (as V202612071800).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CALL audit.attach_row_audit('saas.api_client'::regclass);
