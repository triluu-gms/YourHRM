-- hr: training (People Phase 2, Dev4; BR-PPL-100..102, Labour Code Art. 61-62 [verify-legal], Decree 44/2016
-- [verify-legal]).
--   * hr.training_course        course catalogue (internal / external, cost, validity, certificate)  BR-PPL-100
--   * hr.training_session       classes: schedule, trainer, capacity, cost, enrolment mode             BR-PPL-100
--   * hr.training_enrolment     nomination / self-enrolment with approval, attendance %, result        BR-PPL-100
--   * hr.training_attendance    attendance per class day
--   * hr.training_bond          training commitment / contract, pro-rata refund on early leave        BR-PPL-101
--   * hr.training_requirement   mandatory training rules (e.g. OSH groups) for the compliance report  BR-PPL-102
--   * hr.training_record (P2 shell) + enrolment / course links and the validity end
-- Expand only: new tables and nullable columns on the empty P2 shell hr.training_record.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------------ course
CREATE TABLE hr.training_course (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                 text NOT NULL,
  name                 text NOT NULL,
  category             text,
  delivery_mode        text NOT NULL DEFAULT 'INTERNAL',     -- INTERNAL | EXTERNAL
  provider             text,
  duration_hours       sys.quantity,
  default_cost_amount  sys.money_amount,
  currency_code        sys.currency_code NOT NULL DEFAULT 'VND',
  validity_months      int,                                  -- recertification interval; NULL = no expiry
  issues_certificate   boolean NOT NULL DEFAULT false,
  certificate_type_code text,
  is_safety_training   boolean NOT NULL DEFAULT false,       -- OSH training (Decree 44/2016)
  safety_group_code    text,                                 -- OSH group 1..6
  description          text,
  is_active            boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT training_course_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_course_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT training_course_mode_ck CHECK (delivery_mode IN ('INTERNAL','EXTERNAL')),
  CONSTRAINT training_course_validity_ck CHECK (validity_months IS NULL OR validity_months > 0),
  CONSTRAINT training_course_cost_ck CHECK (default_cost_amount IS NULL OR default_cost_amount >= 0),
  CONSTRAINT training_course_cert_ck CHECK (NOT issues_certificate OR certificate_type_code IS NOT NULL)
);
COMMENT ON TABLE hr.training_course IS 'Training course catalogue (BR-PPL-100).';
COMMENT ON COLUMN hr.training_course.code IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.name IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.category IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.delivery_mode IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.provider IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.duration_hours IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.default_cost_amount IS 'pii:P1';
COMMENT ON COLUMN hr.training_course.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.validity_months IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.issues_certificate IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.certificate_type_code IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.is_safety_training IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.safety_group_code IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.description IS 'pii:P0';
COMMENT ON COLUMN hr.training_course.is_active IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ session
CREATE TABLE hr.training_session (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  course_id            uuid NOT NULL,
  legal_entity_id      uuid,                                 -- -> core.legal_entity (soft); NULL = every LE
  code                 text NOT NULL,
  title                text NOT NULL,
  delivery_mode        text NOT NULL DEFAULT 'INTERNAL',
  provider             text,
  trainer_employment_id uuid,                                -- internal trainer
  trainer_name         text,                                 -- external trainer
  location_text        text,
  start_date           date NOT NULL,
  end_date             date NOT NULL,
  total_hours          sys.quantity NOT NULL,
  capacity             int,
  cost_amount          sys.money_amount,                     -- total cost of the class
  currency_code        sys.currency_code NOT NULL DEFAULT 'VND',
  enrolment_mode       text NOT NULL DEFAULT 'NOMINATION',   -- NOMINATION | SELF_SERVICE | BOTH
  min_attendance_pct   numeric(5,2) NOT NULL DEFAULT 80,
  status               text NOT NULL DEFAULT 'PLANNED',
  completed_at         timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT training_session_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_session_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT training_session_course_fk FOREIGN KEY (tenant_id, course_id) REFERENCES hr.training_course (tenant_id, id),
  CONSTRAINT training_session_trainer_fk FOREIGN KEY (tenant_id, trainer_employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT training_session_mode_ck CHECK (delivery_mode IN ('INTERNAL','EXTERNAL')),
  CONSTRAINT training_session_enrolment_ck CHECK (enrolment_mode IN ('NOMINATION','SELF_SERVICE','BOTH')),
  CONSTRAINT training_session_status_ck CHECK (status IN ('PLANNED','OPEN','IN_PROGRESS','COMPLETED','CANCELLED')),
  CONSTRAINT training_session_dates_ck CHECK (end_date >= start_date),
  CONSTRAINT training_session_hours_ck CHECK (total_hours > 0),
  CONSTRAINT training_session_capacity_ck CHECK (capacity IS NULL OR capacity > 0),
  CONSTRAINT training_session_cost_ck CHECK (cost_amount IS NULL OR cost_amount >= 0),
  CONSTRAINT training_session_attendance_ck CHECK (min_attendance_pct >= 0 AND min_attendance_pct <= 100)
);
CREATE INDEX training_session_course_ix ON hr.training_session (tenant_id, course_id);
CREATE INDEX training_session_dates_ix ON hr.training_session (tenant_id, start_date);
COMMENT ON TABLE hr.training_session IS 'Training class / session of a course (BR-PPL-100).';
COMMENT ON COLUMN hr.training_session.code IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.title IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.delivery_mode IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.provider IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.trainer_name IS 'pii:P1';
COMMENT ON COLUMN hr.training_session.location_text IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.start_date IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.end_date IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.total_hours IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.capacity IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.cost_amount IS 'pii:P1';
COMMENT ON COLUMN hr.training_session.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.enrolment_mode IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.min_attendance_pct IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.status IS 'pii:P0';
COMMENT ON COLUMN hr.training_session.completed_at IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ enrolment
CREATE TABLE hr.training_enrolment (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  session_id           uuid NOT NULL,
  person_id            uuid NOT NULL,
  employment_id        uuid NOT NULL,
  source               text NOT NULL,                        -- NOMINATED | SELF
  status               text NOT NULL,
  attended_hours       sys.quantity,
  attendance_pct       numeric(5,2),
  score                numeric(7,3),
  result_code          text,                                 -- PASS | FAIL
  certificate_id       uuid,
  training_record_id   uuid,
  note                 text,
  completed_at         timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT training_enrolment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_enrolment_session_fk FOREIGN KEY (tenant_id, session_id) REFERENCES hr.training_session (tenant_id, id),
  CONSTRAINT training_enrolment_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT training_enrolment_certificate_fk FOREIGN KEY (tenant_id, certificate_id) REFERENCES hr.certificate (tenant_id, id),
  CONSTRAINT training_enrolment_record_fk FOREIGN KEY (tenant_id, training_record_id) REFERENCES hr.training_record (tenant_id, id),
  CONSTRAINT training_enrolment_source_ck CHECK (source IN ('NOMINATED','SELF')),
  CONSTRAINT training_enrolment_status_ck CHECK (status IN ('PENDING_APPROVAL','ENROLLED','REJECTED','WITHDRAWN',
                                                            'COMPLETED','FAILED','CANCELLED')),
  CONSTRAINT training_enrolment_result_ck CHECK (result_code IS NULL OR result_code IN ('PASS','FAIL'))
);
CREATE UNIQUE INDEX training_enrolment_live_uq ON hr.training_enrolment (tenant_id, session_id, employment_id)
  WHERE status NOT IN ('REJECTED','WITHDRAWN','CANCELLED');
CREATE INDEX training_enrolment_employment_ix ON hr.training_enrolment (tenant_id, employment_id);
COMMENT ON TABLE hr.training_enrolment IS 'Enrolment in a class: nomination or self-enrolment with approval, attendance, result (BR-PPL-100).';
COMMENT ON COLUMN hr.training_enrolment.source IS 'pii:P1';
COMMENT ON COLUMN hr.training_enrolment.status IS 'pii:P1';
COMMENT ON COLUMN hr.training_enrolment.attended_hours IS 'pii:P1';
COMMENT ON COLUMN hr.training_enrolment.attendance_pct IS 'pii:P1';
COMMENT ON COLUMN hr.training_enrolment.score IS 'pii:P2';
COMMENT ON COLUMN hr.training_enrolment.result_code IS 'pii:P2';
COMMENT ON COLUMN hr.training_enrolment.note IS 'pii:P1';
COMMENT ON COLUMN hr.training_enrolment.completed_at IS 'pii:P1';

CREATE TABLE hr.training_attendance (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  enrolment_id         uuid NOT NULL,
  attendance_date      date NOT NULL,
  hours                sys.quantity NOT NULL,
  present              boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  CONSTRAINT training_attendance_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_attendance_enrolment_fk FOREIGN KEY (tenant_id, enrolment_id) REFERENCES hr.training_enrolment (tenant_id, id),
  CONSTRAINT training_attendance_uq UNIQUE (tenant_id, enrolment_id, attendance_date),
  CONSTRAINT training_attendance_hours_ck CHECK (hours >= 0 AND hours <= 24)
);
COMMENT ON TABLE hr.training_attendance IS 'Attendance of an enrolment per class day (BR-PPL-100).';
COMMENT ON COLUMN hr.training_attendance.attendance_date IS 'pii:P1';
COMMENT ON COLUMN hr.training_attendance.hours IS 'pii:P1';
COMMENT ON COLUMN hr.training_attendance.present IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ record (shell)
ALTER TABLE hr.training_record
  ADD COLUMN IF NOT EXISTS course_id uuid,
  ADD COLUMN IF NOT EXISTS enrolment_id uuid,
  ADD COLUMN IF NOT EXISTS valid_until date;
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.training_record'::regclass
                  AND conname = 'training_record_course_fk') THEN
    ALTER TABLE hr.training_record ADD CONSTRAINT training_record_course_fk
      FOREIGN KEY (tenant_id, course_id) REFERENCES hr.training_course (tenant_id, id) NOT VALID;
    ALTER TABLE hr.training_record ADD CONSTRAINT training_record_enrolment_fk
      FOREIGN KEY (tenant_id, enrolment_id) REFERENCES hr.training_enrolment (tenant_id, id) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.training_record VALIDATE CONSTRAINT training_record_course_fk;
ALTER TABLE hr.training_record VALIDATE CONSTRAINT training_record_enrolment_fk;
CREATE INDEX IF NOT EXISTS training_record_course_ix ON hr.training_record (tenant_id, course_id)
  WHERE course_id IS NOT NULL;
COMMENT ON TABLE hr.training_record IS
  'Completed training of a person: from a class (enrolment) or recorded by HR (external); BR-PPL-100/102.';
COMMENT ON COLUMN hr.training_record.course_id IS 'pii:P1';
COMMENT ON COLUMN hr.training_record.enrolment_id IS 'pii:P1';
COMMENT ON COLUMN hr.training_record.valid_until IS 'pii:P1 last day the training counts for compliance (BR-PPL-102)';

-- ------------------------------------------------------------------------------------------------ bond
CREATE TABLE hr.training_bond (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  person_id            uuid NOT NULL,
  employment_id        uuid NOT NULL,
  session_id           uuid,
  enrolment_id         uuid,
  title                text NOT NULL,
  training_cost_amount sys.money_amount NOT NULL,
  currency_code        sys.currency_code NOT NULL DEFAULT 'VND',
  commitment_months    int NOT NULL,
  commitment_start     date NOT NULL,
  commitment_end       date NOT NULL,                        -- inclusive
  refund_method        text NOT NULL DEFAULT 'PRO_RATA',     -- PRO_RATA | FULL
  signed_date          date,
  document_id          uuid,                                 -- -> core.document (soft), signed training contract
  status               text NOT NULL DEFAULT 'DRAFT',
  separation_id        uuid,
  termination_date     date,
  refund_amount        sys.money_amount,
  refund_requested_at  timestamptz,
  waiver_reason        text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT training_bond_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_bond_employment_fk FOREIGN KEY (tenant_id, person_id, employment_id)
    REFERENCES hr.employment (tenant_id, person_id, id),
  CONSTRAINT training_bond_session_fk FOREIGN KEY (tenant_id, session_id) REFERENCES hr.training_session (tenant_id, id),
  CONSTRAINT training_bond_enrolment_fk FOREIGN KEY (tenant_id, enrolment_id) REFERENCES hr.training_enrolment (tenant_id, id),
  CONSTRAINT training_bond_separation_fk FOREIGN KEY (tenant_id, separation_id) REFERENCES hr.separation (tenant_id, id),
  CONSTRAINT training_bond_status_ck CHECK (status IN ('DRAFT','ACTIVE','REFUND_REVIEW','REFUND_REQUESTED','WAIVED',
                                                       'CANCELLED')),
  CONSTRAINT training_bond_method_ck CHECK (refund_method IN ('PRO_RATA','FULL')),
  CONSTRAINT training_bond_months_ck CHECK (commitment_months > 0),
  CONSTRAINT training_bond_dates_ck CHECK (commitment_end >= commitment_start),
  CONSTRAINT training_bond_cost_ck CHECK (training_cost_amount > 0),
  CONSTRAINT training_bond_refund_ck CHECK (refund_amount IS NULL OR refund_amount >= 0),
  CONSTRAINT training_bond_signed_ck CHECK (status IN ('DRAFT','CANCELLED') OR signed_date IS NOT NULL)
);
CREATE INDEX training_bond_employment_ix ON hr.training_bond (tenant_id, employment_id);
COMMENT ON TABLE hr.training_bond IS
  'Training commitment / training contract (BR-PPL-101, Labour Code Art. 62 [verify-legal]); refund on early leave.';
COMMENT ON COLUMN hr.training_bond.title IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.training_cost_amount IS 'pii:P2';
COMMENT ON COLUMN hr.training_bond.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.training_bond.commitment_months IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.commitment_start IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.commitment_end IS 'pii:P1 inclusive';
COMMENT ON COLUMN hr.training_bond.refund_method IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.signed_date IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.status IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.termination_date IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.refund_amount IS 'pii:P2';
COMMENT ON COLUMN hr.training_bond.refund_requested_at IS 'pii:P1';
COMMENT ON COLUMN hr.training_bond.waiver_reason IS 'pii:P2';

-- ------------------------------------------------------------------------------------------------ requirement
CREATE TABLE hr.training_requirement (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                 text NOT NULL,
  name                 text NOT NULL,
  course_id            uuid NOT NULL,
  legal_entity_id      uuid,                                 -- -> core.legal_entity (soft); NULL = every LE
  applies_to           jsonb NOT NULL DEFAULT '{}'::jsonb,   -- {"jobTitleIds":[],"orgUnitIds":[],"locationIds":[]}
  validity_months      int,                                  -- NULL = the course's validity
  new_hire_grace_days  int NOT NULL DEFAULT 30,
  alert_days_before    int NOT NULL DEFAULT 30,
  is_active            boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT training_requirement_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT training_requirement_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT training_requirement_course_fk FOREIGN KEY (tenant_id, course_id) REFERENCES hr.training_course (tenant_id, id),
  CONSTRAINT training_requirement_applies_ck CHECK (jsonb_typeof(applies_to) = 'object'),
  CONSTRAINT training_requirement_validity_ck CHECK (validity_months IS NULL OR validity_months > 0),
  CONSTRAINT training_requirement_days_ck CHECK (new_hire_grace_days >= 0 AND alert_days_before >= 0)
);
COMMENT ON TABLE hr.training_requirement IS 'Mandatory training rule for the compliance report (BR-PPL-102).';
COMMENT ON COLUMN hr.training_requirement.code IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.name IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.applies_to IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.validity_months IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.new_hire_grace_days IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.alert_days_before IS 'pii:P0';
COMMENT ON COLUMN hr.training_requirement.is_active IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ RLS + grants
CALL sys.enable_tenant_rls('hr.training_course');
CALL sys.enable_tenant_rls('hr.training_session');
CALL sys.enable_tenant_rls('hr.training_enrolment');
CALL sys.enable_tenant_rls('hr.training_attendance');
CALL sys.enable_tenant_rls('hr.training_bond');
CALL sys.enable_tenant_rls('hr.training_requirement');
CALL sys.attach_touch_trigger('hr.training_course');
CALL sys.attach_touch_trigger('hr.training_session');
CALL sys.attach_touch_trigger('hr.training_enrolment');
CALL sys.attach_touch_trigger('hr.training_attendance');
CALL sys.attach_touch_trigger('hr.training_bond');
CALL sys.attach_touch_trigger('hr.training_requirement');
GRANT SELECT, INSERT, UPDATE ON hr.training_course, hr.training_session, hr.training_enrolment,
  hr.training_attendance, hr.training_bond, hr.training_requirement TO yhrm_app_hr;
