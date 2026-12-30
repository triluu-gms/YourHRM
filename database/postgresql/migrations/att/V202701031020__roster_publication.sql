-- att (Dev1 ta-p2): rosters (phân ca) by org unit / location for a period, validation and publication
-- (BR-ATT-017/018). att.roster / att.roster_line exist since the baseline (unused in P1).
--
--   * att.roster: + legal_entity_id (scope, legal parameters, close checks), name, the roster it was copied from, the
--     last validation (when, how many findings, how many blocking) and the reason a roster with blocking findings
--     was published anyway (att.roster.override), and the cancellation reason.
--   * att.roster_line: + the shift lead's note; line_version (baseline) is bumped when a published line changes.
--   A published roster line overrides the schedule pattern of that day (WorkScheduleResolver); DRAFT / CANCELLED
--   rosters never reach daily processing. One published line per employment and date is enforced by the service at
--   publication (the line table has no status to index on).
-- Expand only: nullable columns, one index, row audit on the roster header.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.roster ADD COLUMN legal_entity_id uuid;
ALTER TABLE att.roster ADD COLUMN name text;
ALTER TABLE att.roster ADD COLUMN copied_from_id uuid;
ALTER TABLE att.roster ADD COLUMN validated_at timestamptz;
ALTER TABLE att.roster ADD COLUMN finding_count int;
ALTER TABLE att.roster ADD COLUMN blocking_count int;
ALTER TABLE att.roster ADD COLUMN override_reason text;
ALTER TABLE att.roster ADD COLUMN cancel_reason text;
ALTER TABLE att.roster ADD CONSTRAINT roster_span_ck CHECK (period_end - period_start <= 62) NOT VALID;
ALTER TABLE att.roster VALIDATE CONSTRAINT roster_span_ck;
ALTER TABLE att.roster ADD CONSTRAINT roster_cancel_ck CHECK (status <> 'CANCELLED' OR cancel_reason IS NOT NULL) NOT VALID;
ALTER TABLE att.roster VALIDATE CONSTRAINT roster_cancel_ck;

ALTER TABLE att.roster_line ADD COLUMN note text;

CREATE INDEX roster_scope_ix ON att.roster (tenant_id, org_unit_id, period_start);

COMMENT ON COLUMN att.roster.legal_entity_id IS 'pii:P0 legal entity of the roster (soft reference; scope, legal parameters)';
COMMENT ON COLUMN att.roster.name IS 'pii:P0 name shown to the shift lead';
COMMENT ON COLUMN att.roster.copied_from_id IS 'pii:P0 roster this one was copied from (BR-ATT-017)';
COMMENT ON COLUMN att.roster.validated_at IS 'pii:P0 last validation run (BR-ATT-018)';
COMMENT ON COLUMN att.roster.finding_count IS 'pii:P0 findings of the last validation';
COMMENT ON COLUMN att.roster.blocking_count IS 'pii:P0 blocking findings of the last validation';
COMMENT ON COLUMN att.roster.override_reason IS 'pii:P1 why a roster with blocking findings was published (att.roster.override)';
COMMENT ON COLUMN att.roster.cancel_reason IS 'pii:P1 why the roster was cancelled';
COMMENT ON COLUMN att.roster_line.note IS 'pii:P1 note of the shift lead on the planned day';

CALL audit.attach_row_audit('att.roster'::regclass);
