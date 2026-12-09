-- core: platform support access (EP-SAAS-03, BR-SAAS-033/085).
--
-- 1. Row audit on saas.support_grant: every request, decision, first use and end of a support grant lands in the
--    tenant's audit store, attributed to the operator (platform pool, app.operator_id), the approving tenant user, or
--    SYSTEM for the expiry job. Lives in the core location because audit.attach_row_audit does not exist when the
--    saas location runs (same as V202612071800__saas_row_audit.sql).
-- 2. A workflow may be started for a requester outside the tenant (a platform operator asking for a support grant,
--    process type saas.SUPPORT_GRANT): no tenant user account, the requester's name is kept in external_requester.
--    Expand only: requester_user_id becomes nullable, a CHECK keeps one of the two set.
SET lock_timeout = '3s';

CALL audit.attach_row_audit('saas.support_grant'::regclass);

ALTER TABLE core.workflow_instance ALTER COLUMN requester_user_id DROP NOT NULL;
ALTER TABLE core.workflow_instance ADD COLUMN external_requester text;
COMMENT ON COLUMN core.workflow_instance.external_requester IS
  'pii:P1 name of a requester outside the tenant (platform operator); set only when requester_user_id is NULL';
ALTER TABLE core.workflow_instance ADD CONSTRAINT workflow_instance_requester_ck
  CHECK (requester_user_id IS NOT NULL OR external_requester IS NOT NULL) NOT VALID;
ALTER TABLE core.workflow_instance VALIDATE CONSTRAINT workflow_instance_requester_ck;

-- The release loader (run on the platform pool by the operator publish, US-SAAS-015) locks the history row of a
-- release number with SELECT ... FOR UPDATE, which needs the UPDATE privilege. The history itself is never updated.
GRANT UPDATE ON core.master_data_release TO yhrm_platform;
