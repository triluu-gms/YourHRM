-- saas: row audit on the go-live onboarding tables (BR-SAAS-088 "audited adjustment batches", BR-SAAS-072 sign-off,
-- NFR-CORE-008). In the core location because audit.attach_row_audit does not exist yet when the saas location runs
-- (same as V202612071800__saas_row_audit.sql).
SET lock_timeout = '3s';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.golive_cutover','saas.golive_control_total','saas.golive_difference_note',
                           'saas.golive_reconciliation_run','saas.golive_adjustment_batch',
                           'saas.golive_adjustment_line','saas.golive_comparison_note']
  LOOP
    CALL audit.attach_row_audit(t::regclass);
  END LOOP;
END $$;
