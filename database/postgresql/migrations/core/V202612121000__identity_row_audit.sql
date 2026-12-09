-- saas: row audit on the identity and access tables (EP-SAAS-04, BR-SAAS-085, US-SAAS-022 "changes are audited",
-- US-SAAS-029 security events in Core's audit store): password / MFA / session policy changes, the identity actions
-- taken in Keycloak (force logout, MFA reset, login disabled / switched to e-mail OTP) and ESS activations.
-- Lives in the core location because audit.attach_row_audit does not exist when the saas location runs.
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.identity_policy','saas.identity_action','saas.ess_activation']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
