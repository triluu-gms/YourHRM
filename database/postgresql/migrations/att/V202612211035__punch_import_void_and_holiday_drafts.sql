-- att: void of a wrong punch import batch (BR-ATT-025, US-ATT-020; review 2026-12-07 §3.3, Q13) and drafts of the
-- lunar-based VN holidays generated for a year (BR-ATT-002, review §3.3, X5 / Q7).
--
--   * att.punch_import_void   one row per voided import job. Raw punches stay immutable (BR-ATT-027,
--                             att.tg_raw_punch_guard is unchanged): a punch whose import_job_id has a row here is
--                             excluded from daily processing, the quarantine and self-service reads, and the affected
--                             days are recomputed. Append-only. The service refuses the void when a day of the batch
--                             lies in a CLOSED / LOCKED attendance period (Q13 default proposal).
--   * att.holiday_draft       holidays generated from the lunar calendar for one calendar x year (Tết Âm lịch,
--                             Giỗ Tổ Hùng Vương 10/3 âm lịch). A DRAFT for review only: nothing reaches
--                             att.holiday_date (and so daily processing) until an administrator applies it. The
--                             generated dates are NOT released legal data (X5 / Q7 need legal sign-off).
-- Expand only: two new tables.
SET lock_timeout = '3s';

CREATE TABLE att.punch_import_void (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  import_job_id    uuid NOT NULL,                     -- -> core.import_job (soft); = att.raw_punch.import_job_id
  reason           text NOT NULL,
  punch_count      int NOT NULL,
  employment_count int NOT NULL,
  first_work_date  date,
  last_work_date   date,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT punch_import_void_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT punch_import_void_job_uq UNIQUE (tenant_id, import_job_id),
  CONSTRAINT punch_import_void_reason_ck CHECK (length(btrim(reason)) BETWEEN 1 AND 1000),
  CONSTRAINT punch_import_void_counts_ck CHECK (punch_count >= 0 AND employment_count >= 0),
  CONSTRAINT punch_import_void_dates_ck CHECK (last_work_date >= first_work_date)
);
COMMENT ON TABLE att.punch_import_void IS
  'Voided punch import batches (US-ATT-020, Q13): their att.raw_punch rows stay as evidence but are excluded from processing';
COMMENT ON COLUMN att.punch_import_void.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.punch_import_void.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.punch_import_void.import_job_id IS 'pii:P0 Core import job (soft reference) whose punches are void';
COMMENT ON COLUMN att.punch_import_void.reason IS 'pii:P1 why the batch was voided (required)';
COMMENT ON COLUMN att.punch_import_void.punch_count IS 'pii:P0 raw punches of the batch at the time of the void';
COMMENT ON COLUMN att.punch_import_void.employment_count IS 'pii:P0 employments with matched punches in the batch';
COMMENT ON COLUMN att.punch_import_void.first_work_date IS 'pii:P0 first work-date hint of the batch';
COMMENT ON COLUMN att.punch_import_void.last_work_date IS 'pii:P0 last work-date hint of the batch';
COMMENT ON COLUMN att.punch_import_void.created_at IS 'pii:P0 when the batch was voided';
COMMENT ON COLUMN att.punch_import_void.created_by IS 'pii:P1 user account that voided the batch';

-- append-only: a void is never undone (re-import the corrected file instead)
CREATE OR REPLACE FUNCTION att.tg_punch_import_void_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND sys.purge_bypass(OLD.tenant_id) THEN
    RETURN OLD;                                          -- D9 tenant purge (DESIGN §3.7)
  END IF;
  RAISE EXCEPTION 'att.punch_import_void is append-only (US-ATT-020)' USING ERRCODE = '55000';
END $$;
CREATE TRIGGER trg_punch_import_void_guard BEFORE UPDATE OR DELETE ON att.punch_import_void
  FOR EACH ROW EXECUTE FUNCTION att.tg_punch_import_void_guard();

CALL sys.enable_tenant_rls('att.punch_import_void'::regclass);
CALL audit.attach_row_audit('att.punch_import_void'::regclass);
GRANT SELECT, INSERT ON att.punch_import_void TO yhrm_app_att;

CREATE TABLE att.holiday_draft (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  calendar_id      uuid NOT NULL,
  year             smallint NOT NULL,
  generator        text NOT NULL DEFAULT 'LUNAR_VN',
  tz_offset_hours  smallint NOT NULL DEFAULT 7,      -- lunar calendar of Vietnam = UTC+7
  tet_days_before  smallint NOT NULL,               -- Tết days before 1/1 âm lịch (the rest follow it)
  lines            jsonb NOT NULL,                  -- generated dates, see LunarHolidayDrafts.Line
  status           text NOT NULL DEFAULT 'DRAFT',
  decided_at       timestamptz,
  decided_by       uuid,
  decision_note    text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT holiday_draft_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT holiday_draft_calendar_fk FOREIGN KEY (tenant_id, calendar_id) REFERENCES att.holiday_calendar (tenant_id, id),
  CONSTRAINT holiday_draft_year_ck CHECK (year BETWEEN 1900 AND 2199),
  CONSTRAINT holiday_draft_generator_ck CHECK (generator IN ('LUNAR_VN')),
  CONSTRAINT holiday_draft_tz_ck CHECK (tz_offset_hours BETWEEN -12 AND 14),
  CONSTRAINT holiday_draft_tet_ck CHECK (tet_days_before BETWEEN 0 AND 4),
  CONSTRAINT holiday_draft_lines_ck CHECK (jsonb_typeof(lines) = 'array'),
  CONSTRAINT holiday_draft_status_ck CHECK (status IN ('DRAFT','APPLIED','DISCARDED')),
  CONSTRAINT holiday_draft_decided_ck CHECK ((status = 'DRAFT') = (decided_at IS NULL)),
  CONSTRAINT holiday_draft_note_ck CHECK (decision_note IS NULL OR length(decision_note) <= 1000)
);
CREATE UNIQUE INDEX holiday_draft_open_uq ON att.holiday_draft (tenant_id, calendar_id, year) WHERE status = 'DRAFT';
COMMENT ON TABLE att.holiday_draft IS
  'Lunar-based VN holidays generated for one calendar x year, for review (BR-ATT-002); not legal data until applied';
COMMENT ON COLUMN att.holiday_draft.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.holiday_draft.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.holiday_draft.calendar_id IS 'pii:P0 tenant holiday calendar the draft is for';
COMMENT ON COLUMN att.holiday_draft.year IS 'pii:P0 solar year generated';
COMMENT ON COLUMN att.holiday_draft.generator IS 'pii:P0 LUNAR_VN (astronomical new-moon / solar-term algorithm, UTC+7)';
COMMENT ON COLUMN att.holiday_draft.tz_offset_hours IS 'pii:P0 time zone of the lunar calendar (Vietnam UTC+7)';
COMMENT ON COLUMN att.holiday_draft.tet_days_before IS 'pii:P0 Tết days placed before the lunar new year (5 days in all) [verify-legal]';
COMMENT ON COLUMN att.holiday_draft.lines IS 'pii:P0 generated holiday dates';
COMMENT ON COLUMN att.holiday_draft.status IS 'pii:P0 DRAFT | APPLIED | DISCARDED';
COMMENT ON COLUMN att.holiday_draft.decided_at IS 'pii:P0 when it was applied or discarded';
COMMENT ON COLUMN att.holiday_draft.decided_by IS 'pii:P1 user account that applied or discarded it';
COMMENT ON COLUMN att.holiday_draft.decision_note IS 'pii:P1 reviewer note (e.g. the government notice the dates follow)';
COMMENT ON COLUMN att.holiday_draft.created_at IS 'pii:P0';
COMMENT ON COLUMN att.holiday_draft.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.holiday_draft.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.holiday_draft.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.holiday_draft.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.holiday_draft'::regclass);
CALL sys.attach_touch_trigger('att.holiday_draft'::regclass);
CALL audit.attach_row_audit('att.holiday_draft'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.holiday_draft TO yhrm_app_att;
