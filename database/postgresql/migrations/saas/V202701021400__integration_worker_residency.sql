-- saas: integration hub runs through the integration worker and data residency of connectors (BR-SAAS-068; PM
-- decision D-dev4-15 of 2026-12-16).
-- 1. Runs are executed by the worker of queue `integration` (job `integration.Run`, pointer payload {run_id}); the
--    caller's input waits envelope-encrypted on the run (input_enc) and is erased when the run finishes. The run log
--    keeps the masked summary only.
-- 2. A connector whose descriptor sends data outside Vietnam can be activated only after the Tenant Admin records
--    the cross-border transfer impact assessment (PDPL 2025, C3 [verify-legal]): transfer_assessed_*.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.integration_run
  ADD COLUMN input_enc bytea,
  ADD COLUMN job_id    uuid;                                     -- -> saas.job (same schema, soft)
COMMENT ON COLUMN saas.integration_run.input_enc IS 'pii:P3 caller input, envelope-encrypted, erased when finished';
COMMENT ON COLUMN saas.integration_run.job_id IS 'pii:P0';
ALTER TABLE saas.integration_run ADD CONSTRAINT integration_run_input_ck CHECK (status = 'RUNNING' OR input_enc IS NULL);

ALTER TABLE saas.integration_connection
  ADD COLUMN transfer_assessed_at   timestamptz,
  ADD COLUMN transfer_assessed_by   uuid,
  ADD COLUMN transfer_assessment_ref text;
COMMENT ON COLUMN saas.integration_connection.transfer_assessed_at IS 'pii:P0 cross-border transfer assessment recorded';
COMMENT ON COLUMN saas.integration_connection.transfer_assessed_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.integration_connection.transfer_assessment_ref IS 'pii:P1 reference of the assessment document';
ALTER TABLE saas.integration_connection ADD CONSTRAINT integration_connection_assessment_ck
  CHECK ((transfer_assessed_at IS NULL) = (transfer_assessment_ref IS NULL));
