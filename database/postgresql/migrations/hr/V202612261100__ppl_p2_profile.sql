-- hr: People phase 2, profile (Dev2 ppl-p2): BR-PPL-012 VNeID verification, BR-PPL-019 full (certificates),
-- BR-PPL-022 ESS personal-data change requests. BR-PPL-018 uses the baseline hr.emergency_contact as is.
--   * hr.certificate (P2 shell of the baseline) gets its lifecycle: status, source, last expiry alert.
--   * hr.identity_verification   one row per VNeID check of a person (method, level, outcome, matched field names);
--                                the identity values read from the chip / QR are compared in memory and never stored.
--   * hr.personal_change_request one ESS request to change personal data; the proposed values are sealed with the
--                                person's subject key (proposed_enc, may hold P3 such as a new national id), only the
--                                field names are plaintext; approval through Core workflow hr.PERSONAL_DATA_CHANGE.
-- Expand only: new columns are nullable or have defaults; new tables get RLS, row audit and the touch trigger.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------------- certificate
ALTER TABLE hr.certificate ADD COLUMN IF NOT EXISTS status text NOT NULL DEFAULT 'ACTIVE';
ALTER TABLE hr.certificate ADD COLUMN IF NOT EXISTS source text NOT NULL DEFAULT 'APP';
ALTER TABLE hr.certificate ADD COLUMN IF NOT EXISTS expiry_alert_sent_on date;
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.certificate'::regclass
                    AND conname = 'certificate_status_ck') THEN
    ALTER TABLE hr.certificate ADD CONSTRAINT certificate_status_ck
      CHECK (status IN ('ACTIVE','EXPIRED','REVOKED')) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.certificate'::regclass
                    AND conname = 'certificate_source_ck') THEN
    ALTER TABLE hr.certificate ADD CONSTRAINT certificate_source_ck
      CHECK (source IN ('APP','OPENING_LOAD','REC_HANDOFF','IMPORT','TRAINING','ESS')) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.certificate VALIDATE CONSTRAINT certificate_status_ck;
ALTER TABLE hr.certificate VALIDATE CONSTRAINT certificate_source_ck;
COMMENT ON COLUMN hr.certificate.status IS 'pii:P0 ACTIVE | EXPIRED (daily job, past expiry_date) | REVOKED (HR), BR-PPL-019';
COMMENT ON COLUMN hr.certificate.source IS 'pii:P0 APP, ESS (approved change request), TRAINING (BR-PPL-100), IMPORT ...';
COMMENT ON COLUMN hr.certificate.expiry_alert_sent_on IS 'pii:P0 day the last expiry alert went out (idempotent daily job)';
COMMENT ON COLUMN hr.certificate.name IS 'pii:P1 certificate / licence name';
COMMENT ON COLUMN hr.certificate.issuer IS 'pii:P1 issuing body';
COMMENT ON COLUMN hr.certificate.certificate_no IS 'pii:P2 certificate / practising licence number';

-- ------------------------------------------------------------------------------------------- identity verification
CREATE TABLE hr.identity_verification (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id          uuid NOT NULL,
  method             text NOT NULL,                       -- VNEID_QR | VNEID_NFC
  assurance_level    smallint NOT NULL DEFAULT 2,         -- electronic identification level (Decree 69/2024 [verify-legal])
  provider_code      text NOT NULL,                       -- connector code (FAKE in tests / until the SaaS connector)
  provider_ref       text,                                -- the provider's transaction reference
  context            text NOT NULL DEFAULT 'HR',          -- HR | PRE_HIRE | CHANGE_REQUEST | ESS
  outcome            text NOT NULL,                       -- VERIFIED | MISMATCH | FAILED
  matched_fields     text[] NOT NULL DEFAULT '{}',        -- field NAMES only, never values
  mismatched_fields  text[] NOT NULL DEFAULT '{}',
  failure_reason     text,
  verified_at        timestamptz NOT NULL DEFAULT now(),
  requested_by       uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT identity_verification_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT identity_verification_person_fk FOREIGN KEY (tenant_id, person_id) REFERENCES hr.person (tenant_id, id),
  CONSTRAINT identity_verification_method_ck CHECK (method IN ('VNEID_QR','VNEID_NFC')),
  CONSTRAINT identity_verification_context_ck CHECK (context IN ('HR','PRE_HIRE','CHANGE_REQUEST','ESS')),
  CONSTRAINT identity_verification_outcome_ck CHECK (outcome IN ('VERIFIED','MISMATCH','FAILED')),
  CONSTRAINT identity_verification_level_ck CHECK (assurance_level BETWEEN 1 AND 2)
);
CREATE INDEX identity_verification_person_ix ON hr.identity_verification (tenant_id, person_id, verified_at DESC);
COMMENT ON TABLE hr.identity_verification IS
  'BR-PPL-012: VNeID identity checks of a person (method, level, outcome); identity values are compared in memory and never stored';
COMMENT ON COLUMN hr.identity_verification.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.identity_verification.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.identity_verification.person_id IS 'pii:P1 person';
COMMENT ON COLUMN hr.identity_verification.method IS 'pii:P0 VNEID_QR | VNEID_NFC';
COMMENT ON COLUMN hr.identity_verification.assurance_level IS 'pii:P0 electronic identification level (2 = chip / app)';
COMMENT ON COLUMN hr.identity_verification.provider_code IS 'pii:P0 connector code';
COMMENT ON COLUMN hr.identity_verification.provider_ref IS 'pii:P1 provider transaction reference';
COMMENT ON COLUMN hr.identity_verification.context IS 'pii:P0 where the check was made';
COMMENT ON COLUMN hr.identity_verification.outcome IS 'pii:P0 VERIFIED | MISMATCH | FAILED';
COMMENT ON COLUMN hr.identity_verification.matched_fields IS 'pii:P0 names of the fields that matched';
COMMENT ON COLUMN hr.identity_verification.mismatched_fields IS 'pii:P0 names of the fields that did not match';
COMMENT ON COLUMN hr.identity_verification.failure_reason IS 'pii:P1 connector error code / text (no identity values)';
COMMENT ON COLUMN hr.identity_verification.verified_at IS 'pii:P0';
COMMENT ON COLUMN hr.identity_verification.requested_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.identity_verification.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.identity_verification.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.identity_verification.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.identity_verification.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.identity_verification.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.identity_verification'::regclass);
CALL audit.attach_row_audit('hr.identity_verification'::regclass);
CALL sys.attach_touch_trigger('hr.identity_verification'::regclass);
GRANT SELECT, INSERT ON hr.identity_verification TO yhrm_app_hr;

-- ------------------------------------------------------------------------------------- personal change request
CREATE TABLE hr.personal_change_request (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id             uuid NOT NULL,
  employment_id         uuid,                             -- the requester's employment (approver resolution)
  request_type          text NOT NULL,                    -- NAME | IDENTITY | ADDRESS | CONTACT | EMERGENCY_CONTACT | EDUCATION | CERTIFICATE
  channel               text NOT NULL DEFAULT 'ESS',      -- ESS | HR (HR on behalf)
  changed_fields        text[] NOT NULL,                  -- field NAMES only
  proposed_enc          bytea NOT NULL,                   -- JSON of the proposed values, sealed with the person's subject key
  previous_enc          bytea,                            -- JSON of the values the change replaced (names; identifiers as last 4 only)
  subject_key_version   int NOT NULL,
  effective_date        date NOT NULL,
  direct_update         boolean NOT NULL DEFAULT false,   -- every field configured for direct update: applied at once
  evidence_document_id  uuid,                             -- -> core.document (soft): supporting file
  status                text NOT NULL DEFAULT 'PENDING_APPROVAL',
  workflow_instance_id  uuid,                             -- -> core workflow (soft)
  employee_note         text,
  decision_note         text,
  decided_at            timestamptz,
  decided_by            uuid,
  applied_at            timestamptz,
  applied_record_ids    uuid[] NOT NULL DEFAULT '{}',     -- rows written in hr when applied (new address / contact ...)
  submitted_by          uuid,
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid,
  version               int NOT NULL DEFAULT 0,
  CONSTRAINT personal_change_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT personal_change_request_person_fk FOREIGN KEY (tenant_id, person_id) REFERENCES hr.person (tenant_id, id),
  CONSTRAINT personal_change_request_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT personal_change_request_type_ck CHECK (request_type IN ('NAME','IDENTITY','ADDRESS','CONTACT',
    'EMERGENCY_CONTACT','EDUCATION','CERTIFICATE')),
  CONSTRAINT personal_change_request_channel_ck CHECK (channel IN ('ESS','HR')),
  CONSTRAINT personal_change_request_status_ck CHECK (status IN ('PENDING_APPROVAL','APPLIED','REJECTED','CANCELLED','FAILED')),
  CONSTRAINT personal_change_request_fields_ck CHECK (cardinality(changed_fields) > 0),
  CONSTRAINT personal_change_request_note_ck CHECK (employee_note IS NULL OR length(employee_note) <= 2000)
);
CREATE INDEX personal_change_request_person_ix ON hr.personal_change_request (tenant_id, person_id, created_at DESC);
CREATE UNIQUE INDEX personal_change_request_open_uq ON hr.personal_change_request (tenant_id, person_id, request_type)
  WHERE status = 'PENDING_APPROVAL';
COMMENT ON TABLE hr.personal_change_request IS
  'BR-PPL-022: ESS requests to change personal data; values sealed per person, applied with effective-dated history';
COMMENT ON COLUMN hr.personal_change_request.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.personal_change_request.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.personal_change_request.person_id IS 'pii:P1 person';
COMMENT ON COLUMN hr.personal_change_request.employment_id IS 'pii:P1 employment';
COMMENT ON COLUMN hr.personal_change_request.request_type IS 'pii:P0 group of personal data';
COMMENT ON COLUMN hr.personal_change_request.channel IS 'pii:P0 ESS | HR';
COMMENT ON COLUMN hr.personal_change_request.changed_fields IS 'pii:P0 names of the fields the request changes';
COMMENT ON COLUMN hr.personal_change_request.proposed_enc IS 'pii:P3 proposed values (JSON) sealed with the person subject key';
COMMENT ON COLUMN hr.personal_change_request.previous_enc IS 'pii:P2 replaced values (JSON, P3 identifiers as last 4) sealed with the person subject key';
COMMENT ON COLUMN hr.personal_change_request.subject_key_version IS 'pii:P0 subject key version of proposed_enc';
COMMENT ON COLUMN hr.personal_change_request.effective_date IS 'pii:P0 date the change applies from';
COMMENT ON COLUMN hr.personal_change_request.direct_update IS 'pii:P0 applied without approval (tenant setting)';
COMMENT ON COLUMN hr.personal_change_request.evidence_document_id IS 'pii:P1 supporting document (core.document, soft)';
COMMENT ON COLUMN hr.personal_change_request.status IS 'pii:P0 PENDING_APPROVAL | APPLIED | REJECTED | CANCELLED | FAILED';
COMMENT ON COLUMN hr.personal_change_request.workflow_instance_id IS 'pii:P0 Core approval';
COMMENT ON COLUMN hr.personal_change_request.employee_note IS 'pii:P2 free text of the employee';
COMMENT ON COLUMN hr.personal_change_request.decision_note IS 'pii:P2 free text of the approver / HR';
COMMENT ON COLUMN hr.personal_change_request.decided_at IS 'pii:P0';
COMMENT ON COLUMN hr.personal_change_request.decided_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.personal_change_request.applied_at IS 'pii:P0';
COMMENT ON COLUMN hr.personal_change_request.applied_record_ids IS 'pii:P0 hr rows the request wrote';
COMMENT ON COLUMN hr.personal_change_request.submitted_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.personal_change_request.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.personal_change_request.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.personal_change_request.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.personal_change_request.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.personal_change_request.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.personal_change_request'::regclass);
CALL audit.attach_row_audit('hr.personal_change_request'::regclass);
CALL sys.attach_touch_trigger('hr.personal_change_request'::regclass);
GRANT SELECT, INSERT, UPDATE ON hr.personal_change_request TO yhrm_app_hr;
-- certificates are editable records (BR-PPL-019): HR may delete a wrong entry
GRANT DELETE ON hr.certificate TO yhrm_app_hr;
