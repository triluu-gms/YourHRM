-- saas: row audit on the tenant tables of EP-SAAS-01 (BR-SAAS-002 billing party, BR-SAAS-025 tenant settings:
-- "changes are audited"; NFR-CORE-008). Lives in the core location like V202612071800__saas_row_audit.sql, because
-- audit.attach_row_audit does not exist when the saas location runs. yhrm_platform already has the audit plumbing
-- (V202612071800 + V202612081000): operator changes are attributed through app.operator_id.
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.tenant_settings','saas.billing_party','saas.billing_party_legal_entity']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
