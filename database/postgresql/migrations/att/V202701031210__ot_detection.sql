-- att: overtime detected from punches (BR-ATT-043, P2; T&A phase 2 Dev3).
--
--   * att.ot_detection          one row per employment x work date that daily processing examined under an
--                               OT_DETECTION policy set (CONFIRM or AUTO, see att.policy_set): the presence outside the
--                               shift not covered by a request, the minutes counted after the policy's minimum block and
--                               rounding, and the DETECTED overtime requests it produced. Recomputed with the day.
--   * att.overtime_request      source 'DETECTED' was already allowed (DDL). A new consent method 'AUTO_DETECTED' marks
--                               the minutes an AUTO policy approved without a person (up to the policy's limit; never
--                               for a protected worker, never above a cap). Legal reading to confirm (BLLĐ Art. 107(2)).
-- Expand only: a new table and a widened CHECK.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.overtime_request DROP CONSTRAINT overtime_request_consent_method_ck;
ALTER TABLE att.overtime_request ADD CONSTRAINT overtime_request_consent_method_ck
  CHECK (consent_method IS NULL OR consent_method IN ('ESS','PAPER','MANAGER_RECORDED','AUTO_DETECTED')) NOT VALID;
ALTER TABLE att.overtime_request VALIDATE CONSTRAINT overtime_request_consent_method_ck;

CREATE TABLE att.ot_detection (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id      uuid NOT NULL,                       -- -> hr.employment (soft)
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft)
  work_date          date NOT NULL,
  policy_set_id      uuid NOT NULL,
  detection_mode     text NOT NULL,
  uncovered_min      int NOT NULL,                        -- presence outside the shift without a request
  counted_min        int NOT NULL,                        -- after the minimum block and the rounding
  auto_approved_min  int NOT NULL DEFAULT 0,
  pending_confirm_min int NOT NULL DEFAULT 0,             -- in DETECTED drafts waiting for confirmation
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT ot_detection_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT ot_detection_uq UNIQUE (tenant_id, employment_id, work_date),
  CONSTRAINT ot_detection_set_fk FOREIGN KEY (tenant_id, policy_set_id) REFERENCES att.policy_set (tenant_id, id),
  CONSTRAINT ot_detection_mode_ck CHECK (detection_mode IN ('CONFIRM','AUTO')),
  CONSTRAINT ot_detection_minutes_ck CHECK (uncovered_min >= 0 AND counted_min >= 0 AND counted_min <= uncovered_min
                                            AND auto_approved_min >= 0 AND pending_confirm_min >= 0)
);
CREATE INDEX ot_detection_set_ix ON att.ot_detection (tenant_id, policy_set_id);
CREATE INDEX ot_detection_le_ix ON att.ot_detection (tenant_id, legal_entity_id, work_date);
COMMENT ON TABLE att.ot_detection IS 'Overtime detected from punches per employment x day (BR-ATT-043)';
COMMENT ON COLUMN att.ot_detection.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.ot_detection.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.ot_detection.employment_id IS 'pii:P1 employment';
COMMENT ON COLUMN att.ot_detection.legal_entity_id IS 'pii:P0 legal entity';
COMMENT ON COLUMN att.ot_detection.work_date IS 'pii:P1 work date';
COMMENT ON COLUMN att.ot_detection.policy_set_id IS 'pii:P0 OT_DETECTION policy set applied';
COMMENT ON COLUMN att.ot_detection.detection_mode IS 'pii:P0 CONFIRM | AUTO';
COMMENT ON COLUMN att.ot_detection.uncovered_min IS 'pii:P1 presence outside the shift not covered by a request';
COMMENT ON COLUMN att.ot_detection.counted_min IS 'pii:P1 minutes after minimum block and rounding';
COMMENT ON COLUMN att.ot_detection.auto_approved_min IS 'pii:P1 minutes approved automatically (AUTO)';
COMMENT ON COLUMN att.ot_detection.pending_confirm_min IS 'pii:P1 minutes in DETECTED drafts awaiting confirmation';
COMMENT ON COLUMN att.ot_detection.created_at IS 'pii:P0';
COMMENT ON COLUMN att.ot_detection.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.ot_detection.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.ot_detection.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.ot_detection.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.ot_detection'::regclass);
CALL sys.attach_touch_trigger('att.ot_detection'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.ot_detection TO yhrm_app_att;
