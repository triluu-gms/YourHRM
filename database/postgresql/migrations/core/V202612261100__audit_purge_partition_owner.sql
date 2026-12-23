-- core (audit): owner and EXECUTE grant of audit.purge_partition (CORE-P2-22, D-core-20).
-- The function is SECURITY DEFINER with row_security = off: it must run as yhrm_owner (BYPASSRLS, owner of
-- audit.audit_event and its partitions, so it may DETACH / DROP them and read every tenant's rows). Because that is a
-- strong right, only the role of the audit retention job may call it: AuditTasks' task core.AuditRetentionPurge runs
-- AuditRetentionService.purgeExpired on the yhrm.audit.sealer.* connection, i.e. login role yhrm_audit_sealer.
-- Every call logs one append-only audit.retention_purge_log row per tenant (unchanged). DBA to review (decision log).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER FUNCTION audit.purge_partition(text, jsonb) OWNER TO yhrm_owner;
REVOKE ALL ON FUNCTION audit.purge_partition(text, jsonb) FROM PUBLIC;
-- No module runtime role may call it, even if a grant slipped in earlier (default privileges, manual fix).
DO $$
DECLARE
  r text;
BEGIN
  FOR r IN SELECT rolname FROM pg_roles
            WHERE rolname IN ('yhrm_app_core', 'yhrm_app_saas', 'yhrm_app_hr', 'yhrm_app_att', 'yhrm_app_pay',
                              'yhrm_app_rec', 'yhrm_platform', 'yhrm_relay', 'yhrm_reporting', 'yhrm_cdc')
  LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION audit.purge_partition(text, jsonb) FROM %I', r);
  END LOOP;
END $$;
GRANT EXECUTE ON FUNCTION audit.purge_partition(text, jsonb) TO yhrm_audit_sealer;
COMMENT ON FUNCTION audit.purge_partition(text, jsonb) IS
  'BR-CORE-094 / CORE-P2-22: drops one audit.audit_event partition after retention, logging what left (never row DELETE). Owner yhrm_owner (SECURITY DEFINER); EXECUTE only for yhrm_audit_sealer (the retention job).';
