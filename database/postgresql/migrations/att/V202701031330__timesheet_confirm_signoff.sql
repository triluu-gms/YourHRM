-- att: employee confirmation and manager sign-off of the monthly timesheet (BR-ATT-077, BR-ATT-078, T&A phase 2,
-- Dev4). Both are optional per legal entity (Core settings att.timesheet_confirm_enabled /
-- att.timesheet_signoff_required).
--
--   * att.timesheet_confirmation  the employee's answer for one attendance period: CONFIRMED, or DISPUTED with the
--                                 correction requests the dispute opened (BR-ATT-036 flow). One row per period and
--                                 employment, the latest answer; row audit keeps the history.
--   * att.timesheet_signoff       the manager's sign-off of the timesheets of one org unit for one attendance period
--                                 (SIGNED, or REVOKED with a reason), with what was still open when signed. One row per
--                                 period and org unit; row audit keeps the history. When the legal entity requires it,
--                                 a unit with days in the period and no SIGNED row is the close checklist item
--                                 SIGNOFF_MISSING (waivable by HR with a reason, BR-ATT-074).
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE att.timesheet_confirmation (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  period_id          uuid NOT NULL,
  employment_id      uuid NOT NULL,                       -- -> hr.employment (soft)
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft), data scope
  org_unit_id        uuid,                                -- -> core.org_unit (soft), data scope
  status             text NOT NULL,                       -- CONFIRMED | DISPUTED
  comment            text,
  correction_ids     uuid[] NOT NULL DEFAULT '{}',        -- att.timesheet_correction opened by the dispute
  answered_at        timestamptz NOT NULL DEFAULT now(),
  answered_by        uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT timesheet_confirmation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT timesheet_confirmation_uq UNIQUE (tenant_id, period_id, employment_id),
  CONSTRAINT timesheet_confirmation_period_fk FOREIGN KEY (tenant_id, period_id)
    REFERENCES att.attendance_period (tenant_id, id),
  CONSTRAINT timesheet_confirmation_status_ck CHECK (status IN ('CONFIRMED','DISPUTED')),
  CONSTRAINT timesheet_confirmation_comment_ck CHECK (comment IS NULL OR length(comment) <= 1000)
);
CREATE INDEX timesheet_confirmation_scope_ix ON att.timesheet_confirmation (tenant_id, period_id, org_unit_id);
COMMENT ON TABLE att.timesheet_confirmation IS
  'Employee confirmation / dispute of the monthly timesheet (BR-ATT-077); latest answer per period and employment';
COMMENT ON COLUMN att.timesheet_confirmation.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.timesheet_confirmation.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.timesheet_confirmation.period_id IS 'pii:P0 attendance period';
COMMENT ON COLUMN att.timesheet_confirmation.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN att.timesheet_confirmation.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN att.timesheet_confirmation.org_unit_id IS 'pii:P0 org unit at the period end (soft reference)';
COMMENT ON COLUMN att.timesheet_confirmation.status IS 'pii:P1 CONFIRMED | DISPUTED';
COMMENT ON COLUMN att.timesheet_confirmation.comment IS 'pii:P1 free comment of the employee';
COMMENT ON COLUMN att.timesheet_confirmation.correction_ids IS 'pii:P1 correction requests opened by the dispute';
COMMENT ON COLUMN att.timesheet_confirmation.answered_at IS 'pii:P0 when the employee answered';
COMMENT ON COLUMN att.timesheet_confirmation.answered_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.timesheet_confirmation.created_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_confirmation.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_confirmation.version IS 'pii:P0 optimistic lock';

CREATE TABLE att.timesheet_signoff (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  period_id          uuid NOT NULL,
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft), data scope
  org_unit_id        uuid NOT NULL,                       -- -> core.org_unit (soft)
  status             text NOT NULL,                       -- SIGNED | REVOKED
  comment            text,
  employee_count     int NOT NULL DEFAULT 0,              -- employments with days of the unit when signed
  open_exceptions    int NOT NULL DEFAULT 0,              -- blocking day exceptions still open when signed
  open_requests      int NOT NULL DEFAULT 0,              -- requests still pending when signed
  disputed_count     int NOT NULL DEFAULT 0,              -- employees who disputed (BR-ATT-077) when signed
  signed_at          timestamptz,
  signed_by          uuid,
  revoked_at         timestamptz,
  revoked_by         uuid,
  revoke_reason      text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT timesheet_signoff_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT timesheet_signoff_uq UNIQUE (tenant_id, period_id, org_unit_id),
  CONSTRAINT timesheet_signoff_period_fk FOREIGN KEY (tenant_id, period_id)
    REFERENCES att.attendance_period (tenant_id, id),
  CONSTRAINT timesheet_signoff_status_ck CHECK (status IN ('SIGNED','REVOKED')),
  CONSTRAINT timesheet_signoff_revoke_ck CHECK (status <> 'REVOKED' OR revoke_reason IS NOT NULL),
  CONSTRAINT timesheet_signoff_text_ck CHECK ((comment IS NULL OR length(comment) <= 1000)
    AND (revoke_reason IS NULL OR length(revoke_reason) <= 1000)),
  CONSTRAINT timesheet_signoff_counts_ck CHECK (employee_count >= 0 AND open_exceptions >= 0 AND open_requests >= 0
    AND disputed_count >= 0)
);
COMMENT ON TABLE att.timesheet_signoff IS
  'Manager sign-off of an org unit''s timesheets for an attendance period (BR-ATT-078); latest state per unit';
COMMENT ON COLUMN att.timesheet_signoff.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.timesheet_signoff.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.timesheet_signoff.period_id IS 'pii:P0 attendance period';
COMMENT ON COLUMN att.timesheet_signoff.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN att.timesheet_signoff.org_unit_id IS 'pii:P0 org unit (soft reference)';
COMMENT ON COLUMN att.timesheet_signoff.status IS 'pii:P0 SIGNED | REVOKED';
COMMENT ON COLUMN att.timesheet_signoff.comment IS 'pii:P1 comment of the manager';
COMMENT ON COLUMN att.timesheet_signoff.employee_count IS 'pii:P0 employments of the unit in the period when signed';
COMMENT ON COLUMN att.timesheet_signoff.open_exceptions IS 'pii:P0 blocking exceptions open when signed';
COMMENT ON COLUMN att.timesheet_signoff.open_requests IS 'pii:P0 pending requests when signed';
COMMENT ON COLUMN att.timesheet_signoff.disputed_count IS 'pii:P0 disputed timesheets when signed';
COMMENT ON COLUMN att.timesheet_signoff.signed_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_signoff.signed_by IS 'pii:P1 user account of the manager';
COMMENT ON COLUMN att.timesheet_signoff.revoked_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_signoff.revoked_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.timesheet_signoff.revoke_reason IS 'pii:P1 why the sign-off was withdrawn';
COMMENT ON COLUMN att.timesheet_signoff.created_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_signoff.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.timesheet_signoff.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.timesheet_confirmation'::regclass);
CALL audit.attach_row_audit('att.timesheet_confirmation'::regclass);
CALL sys.enable_tenant_rls('att.timesheet_signoff'::regclass);
CALL audit.attach_row_audit('att.timesheet_signoff'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.timesheet_confirmation TO yhrm_app_att;
GRANT SELECT, INSERT, UPDATE ON att.timesheet_signoff TO yhrm_app_att;
