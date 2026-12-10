-- audit: row audit of the SaaS privacy registers (BR-SAAS-080/081/084, NFR-CORE-008): who recorded or withdrew a
-- consent, who published a notice, every step of a data subject request and the notification of a tenant about a
-- security incident (written by the operator back-office, attributed through app.operator_id). Lives in the core
-- location because audit.attach_row_audit does not exist when the saas location runs (as V202612071800).
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.consent_purpose','saas.consent_notice','saas.consent_record',
                           'saas.data_subject_request','saas.security_incident_tenant']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
