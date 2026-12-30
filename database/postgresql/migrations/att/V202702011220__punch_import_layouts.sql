-- att (P2C Dev3, BR-ATT-021 (b) / BR-ATT-025, US-ATT-017; review 2026-12-07 Q9 moved it to P2): column layouts of
-- punch export files defined by the tenant. A layout maps the headers of the tenant's own device / software export to
-- the fields of the standard punch template (ATT_PUNCH_EXCEL) and says how to read its dates, times and in / out
-- values. T&A converts a file with a layout into the standard template, which then goes through Core's import engine
-- exactly like a standard file (validation, dry run, quarantine, partial commit, void).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.punch_import_layout (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  code               text NOT NULL,
  name_vi            text NOT NULL,
  name_en            text,
  header_row         int NOT NULL DEFAULT 1,
  columns            jsonb NOT NULL,                     -- {"enrol_id": "Mã CC", "date_time": "Thời gian", ...}
  date_pattern       text,
  time_pattern       text,
  date_time_pattern  text,
  direction_in       text[] NOT NULL DEFAULT '{}',
  direction_out      text[] NOT NULL DEFAULT '{}',
  default_terminal   text,
  status             text NOT NULL DEFAULT 'ACTIVE',
  version            int NOT NULL DEFAULT 0,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  CONSTRAINT punch_import_layout_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT punch_import_layout_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT punch_import_layout_code_ck CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{0,39}$'),
  CONSTRAINT punch_import_layout_name_ck CHECK (length(name_vi) BETWEEN 1 AND 200),
  CONSTRAINT punch_import_layout_header_ck CHECK (header_row BETWEEN 1 AND 50),
  CONSTRAINT punch_import_layout_columns_ck CHECK (jsonb_typeof(columns) = 'object'),
  CONSTRAINT punch_import_layout_status_ck CHECK (status IN ('ACTIVE','INACTIVE')),
  CONSTRAINT punch_import_layout_patterns_ck CHECK (coalesce(length(date_pattern), 0) <= 40
      AND coalesce(length(time_pattern), 0) <= 40 AND coalesce(length(date_time_pattern), 0) <= 60)
);
COMMENT ON TABLE att.punch_import_layout IS
  'Tenant-defined column layouts of punch export files, converted to the standard template (US-ATT-017, BR-ATT-021/025)';
COMMENT ON COLUMN att.punch_import_layout.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.punch_import_layout.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.punch_import_layout.code IS 'pii:P0 layout code, upper case';
COMMENT ON COLUMN att.punch_import_layout.name_vi IS 'pii:P0 name (VI)';
COMMENT ON COLUMN att.punch_import_layout.name_en IS 'pii:P0 name (EN)';
COMMENT ON COLUMN att.punch_import_layout.header_row IS 'pii:P0 1-based row of the headers in the file (title rows above are skipped)';
COMMENT ON COLUMN att.punch_import_layout.columns IS 'pii:P0 standard field -> header text of the file (terminal, enrol_id, employee_no, punch_date, punch_time, date_time, direction, verify_method)';
COMMENT ON COLUMN att.punch_import_layout.date_pattern IS 'pii:P0 java.time pattern of the date column, NULL = the standard readers';
COMMENT ON COLUMN att.punch_import_layout.time_pattern IS 'pii:P0 pattern of the time column, NULL = HH:mm[:ss]';
COMMENT ON COLUMN att.punch_import_layout.date_time_pattern IS 'pii:P0 pattern of a combined date-time column';
COMMENT ON COLUMN att.punch_import_layout.direction_in IS 'pii:P0 values of the file meaning IN (besides the standard ones)';
COMMENT ON COLUMN att.punch_import_layout.direction_out IS 'pii:P0 values of the file meaning OUT';
COMMENT ON COLUMN att.punch_import_layout.default_terminal IS 'pii:P0 terminal code put on rows of a file without a device column';
COMMENT ON COLUMN att.punch_import_layout.status IS 'pii:P0 ACTIVE | INACTIVE';
COMMENT ON COLUMN att.punch_import_layout.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN att.punch_import_layout.created_at IS 'pii:P0 created';
COMMENT ON COLUMN att.punch_import_layout.created_by IS 'pii:P1 creator';
COMMENT ON COLUMN att.punch_import_layout.updated_at IS 'pii:P0 last change';
COMMENT ON COLUMN att.punch_import_layout.updated_by IS 'pii:P1 last editor';

CALL sys.enable_tenant_rls('att.punch_import_layout'::regclass);
CALL sys.attach_touch_trigger('att.punch_import_layout'::regclass);
CALL audit.attach_row_audit('att.punch_import_layout'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.punch_import_layout TO yhrm_app_att;
