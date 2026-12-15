-- saas: per-category switch of the retention job's apply mode (D-dev2-12, PM 2026-12-15, waiting for PO + DPO).
--   The global yhrm.saas.lifecycle.retention-apply stays false (a request to apply answers 409); once it is turned on,
--   a category is applied only when its effective policy (tenant override, else the global register) has
--   apply_enabled = true, set per category by the DPO after PO + legal agree on its retention period. Otherwise the
--   item is reported APPLY_DISABLED with the dry-run counts.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.retention_policy ADD COLUMN apply_enabled boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN saas.retention_policy.apply_enabled IS
  'pii:P0 the retention job may apply (not only count) this category; off until PO + DPO approve it (D-dev2-12)';

ALTER TABLE saas.retention_run_item DROP CONSTRAINT retention_run_item_outcome_ck;
ALTER TABLE saas.retention_run_item ADD CONSTRAINT retention_run_item_outcome_ck
  CHECK (outcome IN ('DRY_RUN','APPLIED','APPLY_DISABLED','NO_HANDLER','HELD','FAILED'));
