-- hr (P2C Dev2): intake of Recruitment hand-offs (BR-PPL-050..053 People side, BR-REC-050, IN-11, GAP-019).
--   * hr.hire_handoff  one row per rec hire_id (idempotency key of rec.CandidateHired / rec.InternalTransferAccepted):
--                      the "hồ sơ chờ nhận việc". Holds only the thin, non-P3 payload of the event (D7): names (P1),
--                      birth date / gender / nationality (P2) and the assignment group of the accepted offer. P3 and
--                      the compensation group are pulled from Recruitment by hire_id when HR accepts the hand-off
--                      and go straight into hr.person / hr.salary_record; they are never stored here.
--                      RECEIVED -> PROCESSED (employment created, people.HireHandoffProcessed ACCEPTED)
--                               -> REJECTED  (people.HireHandoffProcessed REJECTED)
--                               -> WITHDRAWN (rec.HireWithdrawn before People processed it).
--                      rec.HireAmended after processing sets needs_review (HR applies the change in People).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE hr.hire_handoff (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL,              -- = rec hire_id (soft reference, no FK across schemas)
  handoff_type           text NOT NULL DEFAULT 'NEW_HIRE',
  legal_entity_id        uuid NOT NULL,
  application_id         uuid,
  candidate_id           uuid,
  offer_id               uuid,
  offer_version          int,
  requisition_id         uuid,
  matched_person_id      uuid,
  matched_employment_id  uuid,
  family_name            text,
  middle_name            text,
  given_name             text,
  full_name              text,
  birth_date             date,
  gender_code            text,
  nationality_code       text,
  start_date             date,
  assignment             jsonb NOT NULL DEFAULT '{}'::jsonb,
  work_permit_required   boolean NOT NULL DEFAULT false,
  available_groups       text[] NOT NULL DEFAULT '{}',
  consent_ref_ids        uuid[] NOT NULL DEFAULT '{}',
  source_channel         text,
  amend_seq              int NOT NULL DEFAULT 0,
  needs_review           boolean NOT NULL DEFAULT false,
  review_note            text,
  status                 text NOT NULL DEFAULT 'RECEIVED',
  person_id              uuid,
  employment_id          uuid,
  reject_code            text,
  reject_reason          text,
  received_at            timestamptz NOT NULL DEFAULT now(),
  processed_at           timestamptz,
  processed_by           uuid,
  created_at             timestamptz NOT NULL DEFAULT now(),
  updated_at             timestamptz NOT NULL DEFAULT now(),
  version                int NOT NULL DEFAULT 0,
  CONSTRAINT hire_handoff_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT hire_handoff_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT hire_handoff_person_fk FOREIGN KEY (tenant_id, person_id) REFERENCES hr.person (tenant_id, id),
  CONSTRAINT hire_handoff_type_ck CHECK (handoff_type IN ('NEW_HIRE','INTERNAL_TRANSFER')),
  CONSTRAINT hire_handoff_status_ck CHECK (status IN ('RECEIVED','PROCESSED','REJECTED','WITHDRAWN')),
  CONSTRAINT hire_handoff_processed_ck CHECK (status <> 'PROCESSED' OR employment_id IS NOT NULL),
  CONSTRAINT hire_handoff_rejected_ck CHECK (status <> 'REJECTED' OR reject_code IS NOT NULL)
);
CREATE INDEX hire_handoff_status_ix ON hr.hire_handoff (tenant_id, status, start_date);
CREATE INDEX employment_rec_hire_ix ON hr.employment (tenant_id, rec_hire_id) WHERE rec_hire_id IS NOT NULL;
COMMENT ON TABLE hr.hire_handoff IS 'Recruitment hand-offs waiting for / processed by HR (rec.CandidateHired intake, BR-PPL-050..053).';
COMMENT ON COLUMN hr.hire_handoff.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.id IS 'pii:P0 rec hire_id';
COMMENT ON COLUMN hr.hire_handoff.handoff_type IS 'pii:P0 NEW_HIRE | INTERNAL_TRANSFER';
COMMENT ON COLUMN hr.hire_handoff.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.application_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.candidate_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.offer_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.offer_version IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.requisition_id IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.matched_person_id IS 'pii:P1 existing person found by Recruitment (rehire)';
COMMENT ON COLUMN hr.hire_handoff.matched_employment_id IS 'pii:P1 existing employment (internal transfer)';
COMMENT ON COLUMN hr.hire_handoff.family_name IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.middle_name IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.given_name IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.full_name IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.birth_date IS 'pii:P2';
COMMENT ON COLUMN hr.hire_handoff.gender_code IS 'pii:P2';
COMMENT ON COLUMN hr.hire_handoff.nationality_code IS 'pii:P2';
COMMENT ON COLUMN hr.hire_handoff.start_date IS 'pii:P1 planned start (assignment group)';
COMMENT ON COLUMN hr.hire_handoff.assignment IS 'pii:P1 assignment group of the accepted offer (org unit, position, job, grade, location, manager, contract type / term, probation)';
COMMENT ON COLUMN hr.hire_handoff.work_permit_required IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.available_groups IS 'pii:P0 groups to pull from Recruitment (PERSON_P3, STATUTORY, BANK, COMPENSATION, DOCUMENTS, CONSENTS)';
COMMENT ON COLUMN hr.hire_handoff.consent_ref_ids IS 'pii:P0 rec consent references to re-purpose';
COMMENT ON COLUMN hr.hire_handoff.source_channel IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.amend_seq IS 'pii:P0 last rec.HireAmended applied';
COMMENT ON COLUMN hr.hire_handoff.needs_review IS 'pii:P0 amended or withdrawn after processing: HR applies it in People';
COMMENT ON COLUMN hr.hire_handoff.review_note IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.status IS 'pii:P0 RECEIVED | PROCESSED | REJECTED | WITHDRAWN';
COMMENT ON COLUMN hr.hire_handoff.person_id IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.reject_code IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.reject_reason IS 'pii:P1';
COMMENT ON COLUMN hr.hire_handoff.received_at IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.processed_at IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.processed_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.hire_handoff.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.hire_handoff.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.hire_handoff'::regclass);
CALL audit.attach_row_audit('hr.hire_handoff'::regclass);
CALL sys.attach_touch_trigger('hr.hire_handoff'::regclass);

GRANT SELECT, INSERT, UPDATE ON hr.hire_handoff TO yhrm_app_hr;
