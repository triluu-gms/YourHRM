-- saas: row audit on the tenant tables of platform operations (US-SAAS-058 sender identity, US-SAAS-072 release
-- ring and toggle opt-ins, US-SAAS-075 quotas): "changes are audited" (NFR-CORE-008, BR-SAAS-085). Operator changes
-- carry app.operator_id. In the core location because audit.* does not exist when the saas location runs
-- (as V202612071800__saas_row_audit.sql).
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.mail_sender','saas.tenant_quota','saas.tenant_release_ring',
                           'saas.feature_toggle_choice']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
