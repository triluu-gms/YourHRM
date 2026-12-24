-- att: timesheet confirmation and sign-off follow the figures they were given on (T&A phase 2 round 2, Dev4;
-- decisions D-ta-dev4-08 / D-ta-dev4-09 of 2026-12-23).
--
--   * att.timesheet_confirmation.summary      the employee's period totals (days, hours, codes) when they answered;
--                                             a recalculation that changes them turns a CONFIRMED answer into
--                                             RECONFIRM_REQUIRED (reconfirm_required_at set) and tells the employee.
--   * att.timesheet_signoff.summary_hash      fingerprint of the unit's per-employee totals when signed; a
--                                             recalculation that changes it revokes the sign-off automatically
--                                             (auto_revoked = true, revoked_by null) so SIGNOFF_MISSING is back on
--                                             the close checklist.
--   * att.timesheet_confirm_notice            one row per period x employment x notice kind: the "confirmation
--                                             window is open" notice is sent once per employee (catch-up allowed).
-- Expand only: nullable / defaulted columns, a CHECK widened NOT VALID (validated in V202701051301), one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE att.timesheet_confirmation
  ADD COLUMN summary jsonb,
  ADD COLUMN reconfirm_required_at timestamptz;
ALTER TABLE att.timesheet_confirmation DROP CONSTRAINT timesheet_confirmation_status_ck;
ALTER TABLE att.timesheet_confirmation ADD CONSTRAINT timesheet_confirmation_status_ck
  CHECK (status IN ('CONFIRMED','DISPUTED','RECONFIRM_REQUIRED')) NOT VALID;
ALTER TABLE att.timesheet_confirmation ADD CONSTRAINT timesheet_confirmation_summary_ck
  CHECK (summary IS NULL OR jsonb_typeof(summary) = 'object') NOT VALID;
COMMENT ON COLUMN att.timesheet_confirmation.status IS 'pii:P1 CONFIRMED | DISPUTED | RECONFIRM_REQUIRED';
COMMENT ON COLUMN att.timesheet_confirmation.summary IS
  'pii:P1 period totals of the employee when answered (days, hours, codes); null for answers before 2027-01';
COMMENT ON COLUMN att.timesheet_confirmation.reconfirm_required_at IS
  'pii:P0 when a recalculation changed the totals of a confirmed timesheet';

ALTER TABLE att.timesheet_signoff
  ADD COLUMN summary_hash text,
  ADD COLUMN auto_revoked boolean NOT NULL DEFAULT false;
COMMENT ON COLUMN att.timesheet_signoff.summary_hash IS
  'pii:P0 md5 fingerprint of the unit''s per-employee totals when signed; null for sign-offs before 2027-01';
COMMENT ON COLUMN att.timesheet_signoff.auto_revoked IS
  'pii:P0 revoked by the system because a recalculation changed the figures (D-ta-dev4-09)';

CREATE TABLE att.timesheet_confirm_notice (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  period_id          uuid NOT NULL,
  employment_id      uuid NOT NULL,                       -- -> hr.employment (soft)
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft)
  kind               text NOT NULL,                       -- WINDOW_OPEN
  notified_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT timesheet_confirm_notice_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT timesheet_confirm_notice_uq UNIQUE (tenant_id, period_id, employment_id, kind),
  CONSTRAINT timesheet_confirm_notice_period_fk FOREIGN KEY (tenant_id, period_id)
    REFERENCES att.attendance_period (tenant_id, id),
  CONSTRAINT timesheet_confirm_notice_kind_ck CHECK (kind IN ('WINDOW_OPEN'))
);
COMMENT ON TABLE att.timesheet_confirm_notice IS
  'Notices of timesheet confirmation sent to employees (BR-ATT-077, D-ta-dev4-08): once per period x employment';
COMMENT ON COLUMN att.timesheet_confirm_notice.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.timesheet_confirm_notice.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.timesheet_confirm_notice.period_id IS 'pii:P0 attendance period';
COMMENT ON COLUMN att.timesheet_confirm_notice.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN att.timesheet_confirm_notice.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN att.timesheet_confirm_notice.kind IS 'pii:P0 WINDOW_OPEN';
COMMENT ON COLUMN att.timesheet_confirm_notice.notified_at IS 'pii:P0';

CALL sys.enable_tenant_rls('att.timesheet_confirm_notice'::regclass);
GRANT SELECT, INSERT ON att.timesheet_confirm_notice TO yhrm_app_att;
