-- saas: row audit on the tenant SSO tables (BR-SAAS-040/041, BR-SAAS-085): SSO connections and the "SSO only"
-- groups. Lives in the core location because audit.attach_row_audit does not exist when the saas location runs.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.identity_provider_config','saas.sso_policy']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
