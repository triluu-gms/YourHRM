-- att (Dev1 ta-p2): day swaps with make-up working days (BR-ATT-004, hoán đổi ngày làm việc / ngày làm bù).
--
--   att.day_swap   one swap of a legal entity, optionally narrowed to a location and / or an employee category
--                  (nhóm nhân viên): the working day off_date becomes a day off and the non-working day work_date
--                  becomes a working day with the shift the employee's schedule had on off_date. Applied per employee
--                  in schedule resolution (WorkScheduleResolver) only when, in that employee's own pattern, off_date
--                  is a WORK day and work_date is not; the most specific matching swap of a date wins. The swap is
--                  pay-neutral (no holiday code): the standard days of the period do not change.
--                  The calendar day types SWAP_OFF / SWAP_WORK of att.holiday_date stay unused (government notices
--                  for the public sector are reference data; the employer decides its own swaps here).
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.day_swap (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id         uuid NOT NULL,                   -- -> core.legal_entity (soft)
  location_id             uuid,                            -- -> core.location (soft); NULL = every location
  employee_category_code  text,                            -- People employee category; NULL = every category
  off_date                date NOT NULL,                   -- working day that becomes a day off
  work_date               date NOT NULL,                   -- day off that becomes the make-up working day
  name_vi                 text NOT NULL,
  name_en                 text,
  reason_text             text NOT NULL,
  legal_ref               text,                            -- e.g. the government notice the swap follows
  status                  text NOT NULL DEFAULT 'ACTIVE',
  cancel_reason           text,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT day_swap_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT day_swap_dates_ck CHECK (off_date <> work_date),
  CONSTRAINT day_swap_span_ck CHECK (abs(off_date - work_date) <= 62),
  CONSTRAINT day_swap_status_ck CHECK (status IN ('ACTIVE','CANCELLED')),
  CONSTRAINT day_swap_cancel_ck CHECK ((status = 'CANCELLED') = (cancel_reason IS NOT NULL)),
  CONSTRAINT day_swap_reason_ck CHECK (length(btrim(reason_text)) BETWEEN 1 AND 1000)
);
-- one active swap per scope and date on each side
CREATE UNIQUE INDEX day_swap_off_uq ON att.day_swap
  (tenant_id, legal_entity_id, location_id, employee_category_code, off_date) NULLS NOT DISTINCT
  WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX day_swap_work_uq ON att.day_swap
  (tenant_id, legal_entity_id, location_id, employee_category_code, work_date) NULLS NOT DISTINCT
  WHERE status = 'ACTIVE';
CREATE INDEX day_swap_lookup_ix ON att.day_swap (tenant_id, legal_entity_id, off_date, work_date)
  WHERE status = 'ACTIVE';

COMMENT ON TABLE att.day_swap IS
  'Day swaps with a make-up working day per legal entity (+ location / employee category), BR-ATT-004';
COMMENT ON COLUMN att.day_swap.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.day_swap.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.day_swap.legal_entity_id IS 'pii:P0 legal entity the swap applies to (soft reference)';
COMMENT ON COLUMN att.day_swap.location_id IS 'pii:P0 location the swap is narrowed to, NULL = all';
COMMENT ON COLUMN att.day_swap.employee_category_code IS 'pii:P0 employee category the swap is narrowed to, NULL = all';
COMMENT ON COLUMN att.day_swap.off_date IS 'pii:P0 working day that becomes a day off';
COMMENT ON COLUMN att.day_swap.work_date IS 'pii:P0 day off that becomes the make-up working day';
COMMENT ON COLUMN att.day_swap.name_vi IS 'pii:P0 name shown on schedules (Vietnamese)';
COMMENT ON COLUMN att.day_swap.name_en IS 'pii:P0 name shown on schedules (English)';
COMMENT ON COLUMN att.day_swap.reason_text IS 'pii:P1 why the days are swapped';
COMMENT ON COLUMN att.day_swap.legal_ref IS 'pii:P0 notice or decision the swap follows';
COMMENT ON COLUMN att.day_swap.status IS 'pii:P0 ACTIVE | CANCELLED';
COMMENT ON COLUMN att.day_swap.cancel_reason IS 'pii:P1 why the swap was cancelled';
COMMENT ON COLUMN att.day_swap.created_at IS 'pii:P0 created';
COMMENT ON COLUMN att.day_swap.created_by IS 'pii:P1 user account that created the swap';
COMMENT ON COLUMN att.day_swap.updated_at IS 'pii:P0 last change';
COMMENT ON COLUMN att.day_swap.updated_by IS 'pii:P1 user account of the last change';
COMMENT ON COLUMN att.day_swap.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.day_swap'::regclass);
CALL sys.attach_touch_trigger('att.day_swap'::regclass);
CALL audit.attach_row_audit('att.day_swap'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.day_swap TO yhrm_app_att;
