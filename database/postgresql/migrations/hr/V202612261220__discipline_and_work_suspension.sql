-- hr (Dev3 ppl-p2): labour discipline (BR-PPL-080/081/084, Labour Code art. 122-127 [verify-legal]) and work
-- suspension during an investigation (BR-PPL-082, art. 128 [verify-legal]).
--   * hr.discipline_case      the P2 shell of 003_hr.sql completed: violation category (limitation 6 / 12 months),
--                             limitation deadline and its extension, hearing, union representative, approval
--                             (Core workflow hr.DISCIPLINE + decision DISCIPLINE), sanction period and expungement.
--                             PENDING_APPROVAL is added to the statuses. No fine / pay cut sanction exists (art. 127).
--   * hr.discipline_attendee  who was invited to / attended the hearing (employee, union representative, guardian,
--                             employer representative, witness, lawyer) - art. 122(1) [verify-legal].
--   * hr.work_suspension      suspension of work while a violation is investigated: at most N days (15, 90 in special
--                             cases, legal parameter), salary advance percent (50) for Payroll, outcome.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.discipline_case
  ADD COLUMN legal_entity_id          uuid,
  ADD COLUMN violation_category       text NOT NULL DEFAULT 'GENERAL',
  ADD COLUMN discovered_date          date,
  ADD COLUMN evidence_note            text,
  ADD COLUMN limitation_deadline      date,
  ADD COLUMN limitation_extended_to   date,
  ADD COLUMN limitation_extension_reason text,
  ADD COLUMN hearing_location         text,
  ADD COLUMN invitation_sent_on       date,
  ADD COLUMN hearing_minutes_document_id uuid,
  ADD COLUMN union_representative_note text,
  ADD COLUMN sanction_months          int,
  ADD COLUMN decision_date            date,
  ADD COLUMN workflow_instance_id     uuid,
  ADD COLUMN expunged_on              date,
  ADD COLUMN expunge_kind             text,
  ADD COLUMN expunge_note             text,
  ADD COLUMN cancel_reason            text;

-- the P2 shell is empty: the status list gains PENDING_APPROVAL
ALTER TABLE hr.discipline_case DROP CONSTRAINT discipline_case_status_ck;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_status_ck
  CHECK (status IN ('OPEN','HEARING','PENDING_APPROVAL','DECIDED','EXPUNGED','CLOSED','CANCELLED')) NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_status_ck;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_category_ck
  CHECK (violation_category IN ('GENERAL','FINANCE_ASSET_SECRET')) NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_category_ck;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_expunge_kind_ck
  CHECK (expunge_kind IS NULL OR expunge_kind IN ('AUTO','EARLY')) NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_expunge_kind_ck;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_decided_ck
  CHECK (status NOT IN ('PENDING_APPROVAL','DECIDED','EXPUNGED') OR (sanction_code IS NOT NULL AND sanction_from IS NOT NULL))
  NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_decided_ck;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_months_ck
  CHECK (sanction_months IS NULL OR sanction_months BETWEEN 1 AND 36) NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_months_ck;
CREATE INDEX discipline_case_expunge_ix ON hr.discipline_case (tenant_id, expunge_date) WHERE status = 'DECIDED';

COMMENT ON COLUMN hr.discipline_case.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_case.id IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_case.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.discipline_case.violation_date IS 'pii:P2 date of the violation';
COMMENT ON COLUMN hr.discipline_case.rule_reference IS 'pii:P1 clause of the registered internal labour rules (art. 118-119)';
COMMENT ON COLUMN hr.discipline_case.description IS 'pii:P2 what happened';
COMMENT ON COLUMN hr.discipline_case.hearing_date IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.sanction_code IS 'pii:P2 REPRIMAND | EXTEND_RAISE | DEMOTION | DISMISSAL (art. 124; no fine, art. 127)';
COMMENT ON COLUMN hr.discipline_case.sanction_from IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.sanction_to IS 'pii:P2 end of an EXTEND_RAISE period';
COMMENT ON COLUMN hr.discipline_case.expunge_date IS 'pii:P2 planned expungement date (art. 126, legal parameter)';
COMMENT ON COLUMN hr.discipline_case.damages_amount IS 'pii:P2 unused: material liability is hr.liability_case (BR-PPL-083)';
COMMENT ON COLUMN hr.discipline_case.decision_id IS 'pii:P1 decision DISCIPLINE';
COMMENT ON COLUMN hr.discipline_case.status IS 'pii:P0 OPEN | HEARING | PENDING_APPROVAL | DECIDED | EXPUNGED | CLOSED | CANCELLED';
COMMENT ON COLUMN hr.discipline_case.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_case.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.discipline_case.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_case.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.discipline_case.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.discipline_case.legal_entity_id IS 'pii:P0 employer (soft ref core.legal_entity)';
COMMENT ON COLUMN hr.discipline_case.violation_category IS 'pii:P0 GENERAL | FINANCE_ASSET_SECRET (limitation 6 / 12 months, art. 123)';
COMMENT ON COLUMN hr.discipline_case.discovered_date IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.evidence_note IS 'pii:P2 evidence summary; files in core.document HR_DISCIPLINE_RECORD';
COMMENT ON COLUMN hr.discipline_case.limitation_deadline IS 'pii:P2 violation date + limitation months';
COMMENT ON COLUMN hr.discipline_case.limitation_extended_to IS 'pii:P2 extension when the deadline fell in a protected period (art. 123(2))';
COMMENT ON COLUMN hr.discipline_case.limitation_extension_reason IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.hearing_location IS 'pii:P1';
COMMENT ON COLUMN hr.discipline_case.invitation_sent_on IS 'pii:P2 hearing invitation sent';
COMMENT ON COLUMN hr.discipline_case.hearing_minutes_document_id IS 'pii:P1 signed minutes (core.document, soft)';
COMMENT ON COLUMN hr.discipline_case.union_representative_note IS 'pii:P2 union representative participation (or why none)';
COMMENT ON COLUMN hr.discipline_case.sanction_months IS 'pii:P2 EXTEND_RAISE duration (max legal parameter, 6)';
COMMENT ON COLUMN hr.discipline_case.decision_date IS 'pii:P2 date of the discipline decision (within the limitation)';
COMMENT ON COLUMN hr.discipline_case.workflow_instance_id IS 'pii:P0 Core workflow hr.DISCIPLINE';
COMMENT ON COLUMN hr.discipline_case.expunged_on IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.expunge_kind IS 'pii:P0 AUTO (daily job) | EARLY (art. 126(2))';
COMMENT ON COLUMN hr.discipline_case.expunge_note IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_case.cancel_reason IS 'pii:P2';

CREATE TABLE hr.discipline_attendee (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  case_id           uuid NOT NULL,
  attendee_role     text NOT NULL,
  full_name         text NOT NULL,
  employment_id     uuid,
  invited           boolean NOT NULL DEFAULT true,
  attended          boolean,
  note              text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT discipline_attendee_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT discipline_attendee_case_fk FOREIGN KEY (tenant_id, case_id) REFERENCES hr.discipline_case (tenant_id, id),
  CONSTRAINT discipline_attendee_role_ck CHECK (attendee_role IN ('EMPLOYEE','UNION_REP','EMPLOYER_REP','GUARDIAN',
                                                                  'LAWYER','WITNESS','OTHER')),
  CONSTRAINT discipline_attendee_name_ck CHECK (length(btrim(full_name)) BETWEEN 1 AND 200)
);
CREATE INDEX discipline_attendee_case_ix ON hr.discipline_attendee (tenant_id, case_id);
COMMENT ON TABLE hr.discipline_attendee IS 'Hearing participants of a discipline case (BR-PPL-080).';
COMMENT ON COLUMN hr.discipline_attendee.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.id IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.case_id IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.attendee_role IS 'pii:P0 EMPLOYEE | UNION_REP | EMPLOYER_REP | GUARDIAN | LAWYER | WITNESS | OTHER';
COMMENT ON COLUMN hr.discipline_attendee.full_name IS 'pii:P1 participant name';
COMMENT ON COLUMN hr.discipline_attendee.employment_id IS 'pii:P1 participant employee, when internal';
COMMENT ON COLUMN hr.discipline_attendee.invited IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.attended IS 'pii:P1';
COMMENT ON COLUMN hr.discipline_attendee.note IS 'pii:P2';
COMMENT ON COLUMN hr.discipline_attendee.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.discipline_attendee.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.discipline_attendee.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.discipline_attendee.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.work_suspension (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id     uuid NOT NULL,
  legal_entity_id   uuid NOT NULL,
  case_id           uuid,
  from_date         date NOT NULL,
  to_date           date NOT NULL,
  special_case      boolean NOT NULL DEFAULT false,
  special_reason    text,
  advance_pct       numeric(5,2) NOT NULL,
  reason            text NOT NULL,
  decision_id       uuid,
  status            text NOT NULL DEFAULT 'ACTIVE',
  ended_on          date,
  outcome           text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  period            daterange GENERATED ALWAYS AS (daterange(from_date, to_date, '[]')) STORED,
  CONSTRAINT work_suspension_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT work_suspension_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT work_suspension_case_fk FOREIGN KEY (tenant_id, case_id) REFERENCES hr.discipline_case (tenant_id, id),
  CONSTRAINT work_suspension_decision_fk FOREIGN KEY (tenant_id, decision_id) REFERENCES hr.decision (tenant_id, id),
  CONSTRAINT work_suspension_dates_ck CHECK (to_date >= from_date),
  CONSTRAINT work_suspension_pct_ck CHECK (advance_pct BETWEEN 0 AND 100),
  CONSTRAINT work_suspension_special_ck CHECK (NOT special_case OR special_reason IS NOT NULL),
  CONSTRAINT work_suspension_status_ck CHECK (status IN ('ACTIVE','ENDED','CANCELLED')),
  CONSTRAINT work_suspension_outcome_ck CHECK (outcome IS NULL OR outcome IN ('NOT_DISCIPLINED','DISCIPLINED','DISMISSED')),
  CONSTRAINT work_suspension_ended_ck CHECK (status <> 'ENDED' OR (ended_on IS NOT NULL AND outcome IS NOT NULL))
);
ALTER TABLE hr.work_suspension ADD CONSTRAINT work_suspension_overlap_ex
  EXCLUDE USING gist (tenant_id WITH =, employment_id WITH =, period WITH &&) WHERE (status <> 'CANCELLED');
COMMENT ON TABLE hr.work_suspension IS 'Suspension of work during a discipline investigation (BR-PPL-082, art. 128 [verify-legal]).';
COMMENT ON COLUMN hr.work_suspension.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.work_suspension.id IS 'pii:P0';
COMMENT ON COLUMN hr.work_suspension.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.work_suspension.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.work_suspension.case_id IS 'pii:P1 discipline case investigated';
COMMENT ON COLUMN hr.work_suspension.from_date IS 'pii:P2';
COMMENT ON COLUMN hr.work_suspension.to_date IS 'pii:P2 inclusive';
COMMENT ON COLUMN hr.work_suspension.special_case IS 'pii:P2 special case (up to 90 days instead of 15)';
COMMENT ON COLUMN hr.work_suspension.special_reason IS 'pii:P2';
COMMENT ON COLUMN hr.work_suspension.advance_pct IS 'pii:P2 salary advance during the suspension (legal parameter, 50)';
COMMENT ON COLUMN hr.work_suspension.reason IS 'pii:P2';
COMMENT ON COLUMN hr.work_suspension.decision_id IS 'pii:P1 decision WORK_SUSPENSION';
COMMENT ON COLUMN hr.work_suspension.status IS 'pii:P0 ACTIVE | ENDED | CANCELLED';
COMMENT ON COLUMN hr.work_suspension.ended_on IS 'pii:P2';
COMMENT ON COLUMN hr.work_suspension.outcome IS 'pii:P2 NOT_DISCIPLINED (full pay back) | DISCIPLINED (advance kept) | DISMISSED';
COMMENT ON COLUMN hr.work_suspension.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.work_suspension.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.work_suspension.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.work_suspension.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.work_suspension.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.work_suspension.period IS 'pii:P0 generated';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['hr.discipline_attendee','hr.work_suspension']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL audit.attach_row_audit(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON hr.work_suspension TO yhrm_app_hr;
-- the participant list is replaced as a whole when the hearing is (re)scheduled
GRANT SELECT, INSERT, UPDATE, DELETE ON hr.discipline_attendee TO yhrm_app_hr;
GRANT SELECT, INSERT, UPDATE ON hr.discipline_case TO yhrm_app_hr;
