-- pay: projects of the cost allocation are the customer's ERP project codes, not free UUIDs (BR-PAY-114, decision
-- PAY-P2-07, Payroll phase 2, Dev1). Core has no project catalogue yet; a code can be mapped to one later.
--
--   * pay.cost_allocation_rule.splits      [{costCentreId, projectCode, pct}] (was projectId; existing splits keep
--                                          the old value as their code).
--   * pay.cost_allocation_hours            project_code text replaces project_id (target_key, unique key and target
--                                          CHECK rebuilt on it); source IMPORT added (Excel import PAY_PROJECT_HOURS).
--   * pay.cost_allocation                  project_code text added and used; project_id (P2 baseline column, never
--   * pay.gl_journal_line                  filled with a real project) is no longer written by Payroll.
-- Codes: 1..50 characters, no leading / trailing space. There is no production data in these P2 tables yet: the
-- hours table is rebuilt in place (empty or dev data only), the CHECKs on the baseline tables are added NOT VALID and
-- validated in V202701041045.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- rules: projectId -> projectCode inside the PERCENT splits
UPDATE pay.cost_allocation_rule r
   SET splits = (SELECT coalesce(jsonb_agg(CASE WHEN s ? 'projectId'
                                                THEN (s - 'projectId')
                                                     || jsonb_build_object('projectCode', s -> 'projectId')
                                                ELSE s END ORDER BY o), '[]'::jsonb)
                   FROM jsonb_array_elements(r.splits) WITH ORDINALITY AS e(s, o))
 WHERE r.splits::text LIKE '%projectId%';
COMMENT ON COLUMN pay.cost_allocation_rule.splits IS
  'pii:P0 PERCENT: [{costCentreId, projectCode, pct}] summing to 100 (projectCode = ERP project code, PAY-P2-07)';

-- hours: project_code replaces project_id
ALTER TABLE pay.cost_allocation_hours ADD COLUMN project_code text;
UPDATE pay.cost_allocation_hours SET project_code = project_id::text WHERE project_id IS NOT NULL;
-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.cost_allocation_hours DROP CONSTRAINT cost_allocation_hours_uq;
-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.cost_allocation_hours DROP CONSTRAINT cost_allocation_hours_target_ck;
-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.cost_allocation_hours DROP CONSTRAINT cost_allocation_hours_source_ck;
-- squawk-ignore ban-drop-column
ALTER TABLE pay.cost_allocation_hours DROP COLUMN target_key;
-- squawk-ignore ban-drop-column
ALTER TABLE pay.cost_allocation_hours DROP COLUMN project_id;
-- squawk-ignore adding-field-with-default
ALTER TABLE pay.cost_allocation_hours ADD COLUMN target_key text GENERATED ALWAYS AS
  (coalesce(cost_centre_id::text, '') || '|' || coalesce(project_code, '')) STORED;
-- squawk-ignore constraint-missing-not-valid
ALTER TABLE pay.cost_allocation_hours ADD CONSTRAINT cost_allocation_hours_target_ck
  CHECK (cost_centre_id IS NOT NULL OR project_code IS NOT NULL);
-- squawk-ignore constraint-missing-not-valid
ALTER TABLE pay.cost_allocation_hours ADD CONSTRAINT cost_allocation_hours_project_ck
  CHECK (project_code IS NULL OR (length(project_code) BETWEEN 1 AND 50 AND project_code = btrim(project_code)));
-- squawk-ignore constraint-missing-not-valid
ALTER TABLE pay.cost_allocation_hours ADD CONSTRAINT cost_allocation_hours_source_ck
  CHECK (source IN ('MANUAL','IMPORT','ATT'));
-- squawk-ignore disallowed-unique-constraint
ALTER TABLE pay.cost_allocation_hours ADD CONSTRAINT cost_allocation_hours_uq
  UNIQUE (tenant_id, employment_id, period_month, target_key);
COMMENT ON COLUMN pay.cost_allocation_hours.project_code IS 'pii:P0 ERP project code (PAY-P2-07)';
COMMENT ON COLUMN pay.cost_allocation_hours.target_key IS 'pii:P0 generated: cost centre | project code';
COMMENT ON COLUMN pay.cost_allocation_hours.source IS 'pii:P0 MANUAL | IMPORT | ATT';

-- run allocation and GL journal lines: the project code
ALTER TABLE pay.cost_allocation ADD COLUMN project_code text;
-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.cost_allocation DROP CONSTRAINT cost_allocation_target_ck;
ALTER TABLE pay.cost_allocation ADD CONSTRAINT cost_allocation_target_ck
  CHECK (cost_centre_id IS NOT NULL OR project_code IS NOT NULL OR project_id IS NOT NULL) NOT VALID;
ALTER TABLE pay.cost_allocation ADD CONSTRAINT cost_allocation_project_ck
  CHECK (project_code IS NULL OR (length(project_code) BETWEEN 1 AND 50 AND project_code = btrim(project_code)))
  NOT VALID;
COMMENT ON COLUMN pay.cost_allocation.project_code IS 'pii:P0 ERP project code of the share (PAY-P2-07)';
COMMENT ON COLUMN pay.cost_allocation.project_id IS
  'pii:P0 unused since PAY-P2-07 (project_code), kept for a later Core project catalogue';

ALTER TABLE pay.gl_journal_line ADD COLUMN project_code text;
ALTER TABLE pay.gl_journal_line ADD CONSTRAINT gl_journal_line_project_ck
  CHECK (project_code IS NULL OR length(project_code) BETWEEN 1 AND 50) NOT VALID;
COMMENT ON COLUMN pay.gl_journal_line.project_code IS 'pii:P0 ERP project code of an allocated line (PAY-P2-07)';
COMMENT ON COLUMN pay.gl_journal_line.project_id IS
  'pii:P0 unused since PAY-P2-07 (project_code), kept for a later Core project catalogue';
