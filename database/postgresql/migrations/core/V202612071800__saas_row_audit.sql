-- saas: row audit on the tenant tables that change what a tenant may use or how its payroll is calculated
-- (BR-SAAS-032 / US-SAAS-034 legal-parameter overrides, BR-SAAS-008 entitlements and subscriptions; NFR-CORE-008).
-- Lives in the core location, not saas/: the saas location runs first, before audit.attach_row_audit and
-- audit.tg_row_audit exist (002_core.sql).
--
-- The operator back-office (yhrm_platform) also writes these tables (provisioning, plan changes, overrides of
-- entitlements). Its changes must land in the tenant audit store too (BR-SAAS-085, operator actions attributed via
-- app.operator_id / app.support_grant_id), so it gets the same append-only audit plumbing as yhrm_app.
-- yhrm_platform is not a module role, so sys.cross_schema_grant_violations() is unaffected.
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.legal_param_override_set','saas.legal_param_override',
                           'saas.entitlement','saas.subscription','saas.subscription_item']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;

GRANT USAGE ON SCHEMA audit TO yhrm_platform;
GRANT INSERT ON audit.audit_event TO yhrm_platform;
GRANT EXECUTE ON FUNCTION audit.tg_row_audit(), audit.current_channel(), audit.current_client_ip(),
  audit.current_user_agent(), audit.current_correlation_id() TO yhrm_platform;
