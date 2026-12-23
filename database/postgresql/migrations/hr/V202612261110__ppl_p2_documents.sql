-- hr: People phase 2, documents (Dev2 ppl-p2): BR-PPL-133 + NFR-PPL-012 employee document repository (categories,
-- retention, legal hold, verifiable deletion), BR-PPL-058 / 134 e-signature of contracts, appendices, decisions and
-- letters, BR-PPL-132 HR letters on request, BR-PPL-154 retention purge after separation.
--   * hr.employee_document_category  tenant categories of hr.hr_document.category_code: retention years and anchor,
--                                    statutory floor (legal parameter), confidentiality, ESS visibility.
--   * hr.hr_document                 gets the retention anchor date and the purge time (status PURGED exists).
--   * hr.employee_document_hold      legal holds of a person (all categories or one): block document purge and the
--                                    retention purge of the person while ACTIVE.
--   * hr.employee_document_purge_log append-only, hash-chained per tenant: what was purged, when, why (no PII values).
--   * hr.econtract_envelope          one e-signature envelope of a contract / appendix / decision / letter; the file is
--                                    signed through the platform's e-signature service (Core, PPL-INTEGRATE).
--   * hr.letter_request              an HR letter requested in ESS (or issued by HR), approved through Core workflow
--                                    hr.LETTER_REQUEST, generated from a Core template.
-- Expand only: new columns are nullable or have defaults; new tables get RLS, row audit and the touch trigger.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------- document category
CREATE TABLE hr.employee_document_category (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                 text NOT NULL,
  name_vi              text NOT NULL,
  name_en              text,
  retention_years      int,                                 -- NULL = kept until the person is purged
  retention_anchor     text NOT NULL DEFAULT 'EMPLOYMENT_END', -- EMPLOYMENT_END | UPLOAD
  statutory            boolean NOT NULL DEFAULT false,      -- labour / SI / tax record: legal floor applies
  confidentiality      text NOT NULL DEFAULT 'CONFIDENTIAL',
  ess_visible          boolean NOT NULL DEFAULT false,      -- the employee sees these documents in ESS
  retention_class_code text,                                -- saas / core retention class (EMPLOYEE_FILE ...)
  active               boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT employee_document_category_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT employee_document_category_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT employee_document_category_code_ck CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
  CONSTRAINT employee_document_category_years_ck CHECK (retention_years IS NULL OR retention_years BETWEEN 0 AND 100),
  CONSTRAINT employee_document_category_anchor_ck CHECK (retention_anchor IN ('EMPLOYMENT_END','UPLOAD')),
  CONSTRAINT employee_document_category_conf_ck CHECK (confidentiality IN ('INTERNAL','CONFIDENTIAL','RESTRICTED'))
);
COMMENT ON TABLE hr.employee_document_category IS
  'BR-PPL-133 / NFR-PPL-012: categories of the employee document repository with retention and confidentiality';
COMMENT ON COLUMN hr.employee_document_category.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.employee_document_category.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.employee_document_category.code IS 'pii:P0 hr.hr_document.category_code';
COMMENT ON COLUMN hr.employee_document_category.name_vi IS 'pii:P0 name (Vietnamese)';
COMMENT ON COLUMN hr.employee_document_category.name_en IS 'pii:P0 name (English)';
COMMENT ON COLUMN hr.employee_document_category.retention_years IS 'pii:P0 years kept after the anchor (NULL = until the person is purged)';
COMMENT ON COLUMN hr.employee_document_category.retention_anchor IS 'pii:P0 EMPLOYMENT_END | UPLOAD';
COMMENT ON COLUMN hr.employee_document_category.statutory IS 'pii:P0 legal floor privacy.retention.labour_records_years applies';
COMMENT ON COLUMN hr.employee_document_category.confidentiality IS 'pii:P0 INTERNAL | CONFIDENTIAL | RESTRICTED';
COMMENT ON COLUMN hr.employee_document_category.ess_visible IS 'pii:P0 shown to the employee in ESS';
COMMENT ON COLUMN hr.employee_document_category.retention_class_code IS 'pii:P0 retention class of the Core document';
COMMENT ON COLUMN hr.employee_document_category.active IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_category.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_category.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_category.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_category.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_category.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.employee_document_category'::regclass);
CALL audit.attach_row_audit('hr.employee_document_category'::regclass);
CALL sys.attach_touch_trigger('hr.employee_document_category'::regclass);
GRANT SELECT, INSERT, UPDATE ON hr.employee_document_category TO yhrm_app_hr;

-- -------------------------------------------------------------------------------------------------- hr_document
ALTER TABLE hr.hr_document ADD COLUMN IF NOT EXISTS retention_anchor_date date;
ALTER TABLE hr.hr_document ADD COLUMN IF NOT EXISTS purged_at timestamptz;
COMMENT ON COLUMN hr.hr_document.retention_anchor_date IS 'pii:P0 date the retention runs from (employment end / upload)';
COMMENT ON COLUMN hr.hr_document.purged_at IS 'pii:P0 when the retention purge removed the document';

-- ------------------------------------------------------------------------------------------------- legal hold
CREATE TABLE hr.employee_document_hold (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id       uuid NOT NULL,
  category_code   text,                                   -- NULL = every document and the person's data
  reason          text NOT NULL,
  case_ref        text,
  status          text NOT NULL DEFAULT 'ACTIVE',
  placed_at       timestamptz NOT NULL DEFAULT now(),
  placed_by       uuid,
  released_at     timestamptz,
  released_by     uuid,
  release_reason  text,
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT employee_document_hold_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT employee_document_hold_person_fk FOREIGN KEY (tenant_id, person_id) REFERENCES hr.person (tenant_id, id),
  CONSTRAINT employee_document_hold_status_ck CHECK (status IN ('ACTIVE','RELEASED')),
  CONSTRAINT employee_document_hold_release_ck CHECK (status = 'ACTIVE' OR released_at IS NOT NULL)
);
CREATE INDEX employee_document_hold_person_ix ON hr.employee_document_hold (tenant_id, person_id) WHERE status = 'ACTIVE';
COMMENT ON TABLE hr.employee_document_hold IS
  'NFR-PPL-012 / BR-PPL-154: legal holds; an ACTIVE hold blocks document purge and the retention purge of the person';
COMMENT ON COLUMN hr.employee_document_hold.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.employee_document_hold.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.employee_document_hold.person_id IS 'pii:P1 person';
COMMENT ON COLUMN hr.employee_document_hold.category_code IS 'pii:P0 held category (NULL = all)';
COMMENT ON COLUMN hr.employee_document_hold.reason IS 'pii:P2 free text (dispute, inspection, litigation)';
COMMENT ON COLUMN hr.employee_document_hold.case_ref IS 'pii:P2 case / inspection reference';
COMMENT ON COLUMN hr.employee_document_hold.status IS 'pii:P0 ACTIVE | RELEASED';
COMMENT ON COLUMN hr.employee_document_hold.placed_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_hold.placed_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_hold.released_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_hold.released_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_hold.release_reason IS 'pii:P2 free text';
COMMENT ON COLUMN hr.employee_document_hold.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_hold.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_hold.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_hold.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.employee_document_hold.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.employee_document_hold'::regclass);
CALL audit.attach_row_audit('hr.employee_document_hold'::regclass);
CALL sys.attach_touch_trigger('hr.employee_document_hold'::regclass);
GRANT SELECT, INSERT, UPDATE ON hr.employee_document_hold TO yhrm_app_hr;

-- -------------------------------------------------------------------------------------------------- purge log
CREATE TABLE hr.employee_document_purge_log (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  seq              bigint NOT NULL,                        -- 1, 2, ... per tenant (chain order)
  target           text NOT NULL,                          -- DOCUMENT | PERSON
  person_id        uuid NOT NULL,                          -- soft: the person row may be anonymised
  hr_document_id   uuid,
  document_id      uuid,                                   -- -> core.document (soft)
  category_code    text,
  retention_until  date,
  outcome          text NOT NULL,                          -- PURGED | ANONYMISED_FULL | ANONYMISED_RESTRICTED
  run_ref          text NOT NULL,                          -- job run / request reference
  purged_at        timestamptz NOT NULL DEFAULT now(),
  purged_by        uuid,
  prev_hash        text,                                   -- row_hash of seq - 1 (NULL for seq 1)
  row_hash         text NOT NULL,                          -- sha256 hex of prev_hash and this row's fields
  CONSTRAINT employee_document_purge_log_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT employee_document_purge_log_seq_uq UNIQUE (tenant_id, seq),
  CONSTRAINT employee_document_purge_log_target_ck CHECK (target IN ('DOCUMENT','PERSON')),
  CONSTRAINT employee_document_purge_log_outcome_ck CHECK (outcome IN ('PURGED','ANONYMISED_FULL','ANONYMISED_RESTRICTED'))
);
CREATE INDEX employee_document_purge_log_person_ix ON hr.employee_document_purge_log (tenant_id, person_id);
COMMENT ON TABLE hr.employee_document_purge_log IS
  'NFR-PPL-012 / BR-PPL-154: verifiable deletion log, append-only and hash-chained per tenant; no personal values';
COMMENT ON COLUMN hr.employee_document_purge_log.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.employee_document_purge_log.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.employee_document_purge_log.seq IS 'pii:P0 chain order';
COMMENT ON COLUMN hr.employee_document_purge_log.target IS 'pii:P0 DOCUMENT | PERSON';
COMMENT ON COLUMN hr.employee_document_purge_log.person_id IS 'pii:P1 person (pseudonymous after anonymisation)';
COMMENT ON COLUMN hr.employee_document_purge_log.hr_document_id IS 'pii:P0 purged hr.hr_document row';
COMMENT ON COLUMN hr.employee_document_purge_log.document_id IS 'pii:P0 Core document';
COMMENT ON COLUMN hr.employee_document_purge_log.category_code IS 'pii:P0 category';
COMMENT ON COLUMN hr.employee_document_purge_log.retention_until IS 'pii:P0 retention end that was reached';
COMMENT ON COLUMN hr.employee_document_purge_log.outcome IS 'pii:P0 PURGED | ANONYMISED_FULL | ANONYMISED_RESTRICTED';
COMMENT ON COLUMN hr.employee_document_purge_log.run_ref IS 'pii:P0 job run reference';
COMMENT ON COLUMN hr.employee_document_purge_log.purged_at IS 'pii:P0';
COMMENT ON COLUMN hr.employee_document_purge_log.purged_by IS 'pii:P1 user account (NULL = scheduled job)';
COMMENT ON COLUMN hr.employee_document_purge_log.prev_hash IS 'pii:P0 hash chain';
COMMENT ON COLUMN hr.employee_document_purge_log.row_hash IS 'pii:P0 hash chain';

CALL sys.enable_tenant_rls('hr.employee_document_purge_log'::regclass);
GRANT SELECT, INSERT ON hr.employee_document_purge_log TO yhrm_app_hr;

-- -------------------------------------------------------------------------------------------- e-sign envelope
CREATE TABLE hr.econtract_envelope (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  subject_type            text NOT NULL,                  -- CONTRACT | APPENDIX | DECISION | LETTER
  subject_id              uuid NOT NULL,                  -- hr row of subject_type (polymorphic, no FK)
  person_id               uuid NOT NULL,
  employment_id           uuid,
  legal_entity_id         uuid NOT NULL,                  -- -> core.legal_entity (soft)
  document_id             uuid NOT NULL,                  -- -> core.document (soft): the PDF sent
  signed_document_id      uuid,                           -- -> core.document (soft): the signed PDF
  provider_code           text,
  provider_ref            text,
  status                  text NOT NULL DEFAULT 'DRAFT',
  signers                 jsonb NOT NULL DEFAULT '[]',    -- [{order, role, name, email, status, signedAt}]
  certificates            jsonb,                          -- certificate evidence of the signatures (no private data)
  audit_trail             jsonb,                          -- provider event log
  decline_reason          text,
  national_platform_status text NOT NULL DEFAULT 'NONE',  -- NONE | PENDING | REGISTERED | FAILED
  national_platform_ref   text,
  national_platform_error text,
  sent_at                 timestamptz,
  completed_at            timestamptz,
  expires_on              date,
  last_polled_at          timestamptz,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT econtract_envelope_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT econtract_envelope_person_fk FOREIGN KEY (tenant_id, person_id) REFERENCES hr.person (tenant_id, id),
  CONSTRAINT econtract_envelope_subject_ck CHECK (subject_type IN ('CONTRACT','APPENDIX','DECISION','LETTER')),
  CONSTRAINT econtract_envelope_status_ck CHECK (status IN ('DRAFT','SENT','EMPLOYEE_SIGNED','EMPLOYER_SIGNED',
                                                           'COMPLETED','DECLINED','EXPIRED','CANCELLED','FAILED')),
  CONSTRAINT econtract_envelope_national_ck CHECK (national_platform_status IN ('NONE','PENDING','REGISTERED','FAILED'))
);
CREATE UNIQUE INDEX econtract_envelope_open_uq ON hr.econtract_envelope (tenant_id, subject_type, subject_id)
  WHERE status IN ('DRAFT','SENT','EMPLOYEE_SIGNED','EMPLOYER_SIGNED');
CREATE INDEX econtract_envelope_person_ix ON hr.econtract_envelope (tenant_id, person_id);
CREATE INDEX econtract_envelope_open_ix ON hr.econtract_envelope (tenant_id, status)
  WHERE status IN ('SENT','EMPLOYEE_SIGNED','EMPLOYER_SIGNED');
COMMENT ON TABLE hr.econtract_envelope IS
  'BR-PPL-058 / 134: e-signature envelope of a contract, appendix, decision or letter (signed through Core e-signature)';
COMMENT ON COLUMN hr.econtract_envelope.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.econtract_envelope.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.econtract_envelope.subject_type IS 'pii:P0 CONTRACT | APPENDIX | DECISION | LETTER';
COMMENT ON COLUMN hr.econtract_envelope.subject_id IS 'pii:P0 signed record';
COMMENT ON COLUMN hr.econtract_envelope.person_id IS 'pii:P1 person';
COMMENT ON COLUMN hr.econtract_envelope.employment_id IS 'pii:P1 employment';
COMMENT ON COLUMN hr.econtract_envelope.legal_entity_id IS 'pii:P0 employer';
COMMENT ON COLUMN hr.econtract_envelope.document_id IS 'pii:P1 PDF sent for signature';
COMMENT ON COLUMN hr.econtract_envelope.signed_document_id IS 'pii:P1 signed PDF';
COMMENT ON COLUMN hr.econtract_envelope.provider_code IS 'pii:P0 e-signature provider';
COMMENT ON COLUMN hr.econtract_envelope.provider_ref IS 'pii:P1 provider envelope reference';
COMMENT ON COLUMN hr.econtract_envelope.status IS 'pii:P0 envelope state';
COMMENT ON COLUMN hr.econtract_envelope.signers IS 'pii:P2 signer names and e-mail addresses in signing order';
COMMENT ON COLUMN hr.econtract_envelope.certificates IS 'pii:P1 certificate subject / issuer / serial / signing time';
COMMENT ON COLUMN hr.econtract_envelope.audit_trail IS 'pii:P1 provider event log';
COMMENT ON COLUMN hr.econtract_envelope.decline_reason IS 'pii:P2 free text of the signer';
COMMENT ON COLUMN hr.econtract_envelope.national_platform_status IS 'pii:P0 national e-labour-contract platform registration';
COMMENT ON COLUMN hr.econtract_envelope.national_platform_ref IS 'pii:P1 platform reference';
COMMENT ON COLUMN hr.econtract_envelope.national_platform_error IS 'pii:P0 last platform error code';
COMMENT ON COLUMN hr.econtract_envelope.sent_at IS 'pii:P0';
COMMENT ON COLUMN hr.econtract_envelope.completed_at IS 'pii:P0';
COMMENT ON COLUMN hr.econtract_envelope.expires_on IS 'pii:P0 signing deadline';
COMMENT ON COLUMN hr.econtract_envelope.last_polled_at IS 'pii:P0';
COMMENT ON COLUMN hr.econtract_envelope.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.econtract_envelope.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.econtract_envelope.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.econtract_envelope.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.econtract_envelope.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.econtract_envelope'::regclass);
CALL audit.attach_row_audit('hr.econtract_envelope'::regclass);
CALL sys.attach_touch_trigger('hr.econtract_envelope'::regclass);
GRANT SELECT, INSERT, UPDATE ON hr.econtract_envelope TO yhrm_app_hr;

-- ---------------------------------------------------------------------------------------------- letter request
CREATE TABLE hr.letter_request (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id             uuid NOT NULL,
  employment_id         uuid NOT NULL,
  letter_type           text NOT NULL,                    -- EMPLOYMENT_CONFIRMATION | INCOME_CONFIRMATION | VISA_SUPPORT | WORK_EXPERIENCE
  language              text NOT NULL DEFAULT 'VI',       -- VI | EN
  purpose               text,
  addressee             text,
  income_months         int,                              -- INCOME_CONFIRMATION: months of income shown
  channel               text NOT NULL DEFAULT 'ESS',      -- ESS | HR
  status                text NOT NULL DEFAULT 'PENDING_APPROVAL',
  workflow_instance_id  uuid,                             -- -> core.workflow_instance (soft)
  document_id           uuid,                             -- -> core.document (soft): the generated letter
  document_number       text,
  hr_document_id        uuid,
  decision_note         text,
  failure_reason        text,
  requested_by          uuid,
  issued_at             timestamptz,
  issued_by             uuid,
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid,
  version               int NOT NULL DEFAULT 0,
  CONSTRAINT letter_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT letter_request_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT letter_request_type_ck CHECK (letter_type IN ('EMPLOYMENT_CONFIRMATION','INCOME_CONFIRMATION',
                                                           'VISA_SUPPORT','WORK_EXPERIENCE')),
  CONSTRAINT letter_request_language_ck CHECK (language IN ('VI','EN')),
  CONSTRAINT letter_request_channel_ck CHECK (channel IN ('ESS','HR')),
  CONSTRAINT letter_request_status_ck CHECK (status IN ('PENDING_APPROVAL','ISSUED','REJECTED','CANCELLED','FAILED')),
  CONSTRAINT letter_request_months_ck CHECK (income_months IS NULL OR income_months BETWEEN 1 AND 24)
);
CREATE INDEX letter_request_person_ix ON hr.letter_request (tenant_id, person_id, created_at DESC);
CREATE INDEX letter_request_status_ix ON hr.letter_request (tenant_id, status);
COMMENT ON TABLE hr.letter_request IS 'BR-PPL-132: HR letters on request (ESS → approval → generated from a Core template)';
COMMENT ON COLUMN hr.letter_request.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.letter_request.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.letter_request.person_id IS 'pii:P1 person';
COMMENT ON COLUMN hr.letter_request.employment_id IS 'pii:P1 employment';
COMMENT ON COLUMN hr.letter_request.letter_type IS 'pii:P0 letter type';
COMMENT ON COLUMN hr.letter_request.language IS 'pii:P0 VI | EN';
COMMENT ON COLUMN hr.letter_request.purpose IS 'pii:P2 free text of the employee (bank loan, visa ...)';
COMMENT ON COLUMN hr.letter_request.addressee IS 'pii:P2 free text (bank, embassy ...)';
COMMENT ON COLUMN hr.letter_request.income_months IS 'pii:P0 months of income on an income confirmation';
COMMENT ON COLUMN hr.letter_request.channel IS 'pii:P0 ESS | HR';
COMMENT ON COLUMN hr.letter_request.status IS 'pii:P0 PENDING_APPROVAL | ISSUED | REJECTED | CANCELLED | FAILED';
COMMENT ON COLUMN hr.letter_request.workflow_instance_id IS 'pii:P0 Core approval';
COMMENT ON COLUMN hr.letter_request.document_id IS 'pii:P1 generated letter';
COMMENT ON COLUMN hr.letter_request.document_number IS 'pii:P0 letter number';
COMMENT ON COLUMN hr.letter_request.hr_document_id IS 'pii:P0 repository entry of the letter';
COMMENT ON COLUMN hr.letter_request.decision_note IS 'pii:P2 free text of the approver';
COMMENT ON COLUMN hr.letter_request.failure_reason IS 'pii:P0 error code';
COMMENT ON COLUMN hr.letter_request.requested_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.letter_request.issued_at IS 'pii:P0';
COMMENT ON COLUMN hr.letter_request.issued_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.letter_request.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.letter_request.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.letter_request.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.letter_request.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.letter_request.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.letter_request'::regclass);
CALL audit.attach_row_audit('hr.letter_request'::regclass);
CALL sys.attach_touch_trigger('hr.letter_request'::regclass);
GRANT SELECT, INSERT, UPDATE ON hr.letter_request TO yhrm_app_hr;
