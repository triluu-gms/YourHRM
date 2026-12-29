-- hr: performance appraisal (People Phase 2, Dev4; BR-PPL-090..094, process P6, OUT-27).
--   * hr.appraisal_template           form: goal / competency weights, competencies, rating scale + distribution guide
--   * hr.appraisal_cycle              period, population filter, template, phase deadlines (BR-PPL-090)
--   * hr.kpi_library                  KPI catalogue (BR-PPL-091)
--   * hr.kpi_goal / kpi_goal_checkin  cascaded goals company -> org unit -> person, OKR key results, progress check-ins
--   * hr.appraisal (P2 shell)         + cycle / template / probation contract, scores, calibration, acknowledgement
--   * hr.appraisal_review             self / manager / peer (360) reviews (BR-PPL-092)
--   * hr.appraisal_calibration_session calibration sessions of a cycle (BR-PPL-092)
-- Expand only: new tables and nullable columns on the empty P2 shell hr.appraisal.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------------ template
CREATE TABLE hr.appraisal_template (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                 text NOT NULL,
  name                 text NOT NULL,
  template_type        text NOT NULL,                       -- KPI | OKR | COMPETENCY | MIXED | PROBATION
  goal_weight          numeric(5,2) NOT NULL DEFAULT 100,   -- % of the overall score from goals (KPI / OKR)
  competency_weight    numeric(5,2) NOT NULL DEFAULT 0,     -- % from competencies; goal + competency = 100
  score_max            numeric(7,3) NOT NULL DEFAULT 5,     -- every criterion is scored 0..score_max
  competencies         jsonb NOT NULL DEFAULT '[]'::jsonb,  -- [{"code","name","weight"}], weights sum to 100
  rating_scale         jsonb NOT NULL DEFAULT '[]'::jsonb,  -- [{"code","name","minScore","guidePct"}]
  is_active            boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT appraisal_template_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT appraisal_template_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT appraisal_template_type_ck CHECK (template_type IN ('KPI','OKR','COMPETENCY','MIXED','PROBATION')),
  CONSTRAINT appraisal_template_weight_ck CHECK (goal_weight >= 0 AND competency_weight >= 0
                                                 AND goal_weight + competency_weight = 100),
  CONSTRAINT appraisal_template_score_max_ck CHECK (score_max > 0),
  CONSTRAINT appraisal_template_json_ck CHECK (jsonb_typeof(competencies) = 'array'
                                               AND jsonb_typeof(rating_scale) = 'array')
);
COMMENT ON TABLE hr.appraisal_template IS 'Appraisal form (BR-PPL-090/094): weights, competencies, rating scale and calibration guide.';
COMMENT ON COLUMN hr.appraisal_template.code IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.name IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.template_type IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.goal_weight IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.competency_weight IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.score_max IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.competencies IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_template.rating_scale IS 'pii:P0 guidePct = calibration distribution guide';
COMMENT ON COLUMN hr.appraisal_template.is_active IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ cycle
CREATE TABLE hr.appraisal_cycle (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id      uuid,                                -- -> core.legal_entity (soft); NULL = every LE
  code                 text NOT NULL,
  name                 text NOT NULL,
  cycle_type           text NOT NULL,                       -- ANNUAL | SEMI_ANNUAL | QUARTERLY | MONTHLY_KPI
  period_start         date NOT NULL,
  period_end           date NOT NULL,
  template_id          uuid NOT NULL,
  population           jsonb NOT NULL DEFAULT '{}'::jsonb,  -- {"orgUnitIds":[],"locationIds":[],"jobTitleIds":[],"hiredOnOrBefore":"..."}
  phase                text NOT NULL DEFAULT 'PLANNING',
  goal_setting_due     date,
  mid_review_due       date,
  self_review_due      date,
  manager_review_due   date,
  calibration_due      date,
  peer_review_enabled  boolean NOT NULL DEFAULT false,
  launched_at          timestamptz,
  finalised_at         timestamptz,
  finalised_by         uuid,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT appraisal_cycle_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT appraisal_cycle_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT appraisal_cycle_template_fk FOREIGN KEY (tenant_id, template_id) REFERENCES hr.appraisal_template (tenant_id, id),
  CONSTRAINT appraisal_cycle_type_ck CHECK (cycle_type IN ('ANNUAL','SEMI_ANNUAL','QUARTERLY','MONTHLY_KPI')),
  CONSTRAINT appraisal_cycle_phase_ck CHECK (phase IN ('PLANNING','GOAL_SETTING','MID_REVIEW','SELF_REVIEW',
                                                       'MANAGER_REVIEW','CALIBRATION','CLOSED','CANCELLED')),
  CONSTRAINT appraisal_cycle_period_ck CHECK (period_end >= period_start),
  CONSTRAINT appraisal_cycle_population_ck CHECK (jsonb_typeof(population) = 'object')
);
CREATE INDEX appraisal_cycle_template_ix ON hr.appraisal_cycle (tenant_id, template_id);
COMMENT ON TABLE hr.appraisal_cycle IS 'Appraisal cycle (BR-PPL-090): period, population, template, phase deadlines.';
COMMENT ON COLUMN hr.appraisal_cycle.code IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.name IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.cycle_type IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.period_start IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.period_end IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.population IS 'pii:P1 filter of org units / locations / job titles';
COMMENT ON COLUMN hr.appraisal_cycle.phase IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.goal_setting_due IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.mid_review_due IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.self_review_due IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.manager_review_due IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.calibration_due IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.peer_review_enabled IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.launched_at IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.finalised_at IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_cycle.finalised_by IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ KPI library
CREATE TABLE hr.kpi_library (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  code                 text NOT NULL,
  name                 text NOT NULL,
  description          text,
  category             text,
  unit                 text,
  direction            text NOT NULL DEFAULT 'HIGHER_BETTER', -- HIGHER_BETTER | LOWER_BETTER | TARGET
  default_weight       numeric(5,2),
  is_active            boolean NOT NULL DEFAULT true,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT kpi_library_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT kpi_library_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT kpi_library_direction_ck CHECK (direction IN ('HIGHER_BETTER','LOWER_BETTER','TARGET')),
  CONSTRAINT kpi_library_weight_ck CHECK (default_weight IS NULL OR (default_weight > 0 AND default_weight <= 100))
);
COMMENT ON TABLE hr.kpi_library IS 'KPI catalogue (BR-PPL-091).';
COMMENT ON COLUMN hr.kpi_library.code IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.name IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.description IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.category IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.unit IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.direction IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.default_weight IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_library.is_active IS 'pii:P0';

-- ------------------------------------------------------------------------------------------------ appraisal (shell)
ALTER TABLE hr.appraisal
  ADD COLUMN IF NOT EXISTS cycle_id uuid,
  ADD COLUMN IF NOT EXISTS template_id uuid,
  ADD COLUMN IF NOT EXISTS contract_id uuid,
  ADD COLUMN IF NOT EXISTS goals_status text NOT NULL DEFAULT 'DRAFT',
  ADD COLUMN IF NOT EXISTS self_score numeric(7,3),
  ADD COLUMN IF NOT EXISTS manager_score numeric(7,3),
  ADD COLUMN IF NOT EXISTS proposed_rating_code text,
  ADD COLUMN IF NOT EXISTS recommendation text,
  ADD COLUMN IF NOT EXISTS calibration_session_id uuid,
  ADD COLUMN IF NOT EXISTS calibration_reason text,
  ADD COLUMN IF NOT EXISTS calibrated_by uuid,
  ADD COLUMN IF NOT EXISTS calibrated_at timestamptz,
  ADD COLUMN IF NOT EXISTS finalised_by uuid,
  ADD COLUMN IF NOT EXISTS acknowledged_at timestamptz,
  ADD COLUMN IF NOT EXISTS employee_comment text,
  ADD COLUMN IF NOT EXISTS probation_decision_id uuid;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.appraisal'::regclass AND conname = 'appraisal_cycle_fk') THEN
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_cycle_fk
      FOREIGN KEY (tenant_id, cycle_id) REFERENCES hr.appraisal_cycle (tenant_id, id) NOT VALID;
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_template_fk
      FOREIGN KEY (tenant_id, template_id) REFERENCES hr.appraisal_template (tenant_id, id) NOT VALID;
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_contract_fk
      FOREIGN KEY (tenant_id, contract_id) REFERENCES hr.contract (tenant_id, id) NOT VALID;
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_goals_status_ck
      CHECK (goals_status IN ('DRAFT','SUBMITTED','APPROVED','RETURNED')) NOT VALID;
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_recommendation_ck
      CHECK (recommendation IS NULL OR recommendation IN ('PASS','FAIL')) NOT VALID;
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_probation_ck
      CHECK (appraisal_type <> 'PROBATION' OR contract_id IS NOT NULL) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_cycle_fk;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_template_fk;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_contract_fk;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_goals_status_ck;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_recommendation_ck;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_probation_ck;

CREATE INDEX IF NOT EXISTS appraisal_cycle_ix ON hr.appraisal (tenant_id, cycle_id) WHERE cycle_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS appraisal_contract_ix ON hr.appraisal (tenant_id, contract_id) WHERE contract_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS appraisal_reviewer_ix ON hr.appraisal (tenant_id, reviewer_employment_id);

COMMENT ON TABLE hr.appraisal IS
  'One appraisal per employee and cycle (BR-PPL-090..093) or per probation contract (BR-PPL-094); FINALISED = locked.';
COMMENT ON COLUMN hr.appraisal.cycle_id IS 'pii:P1 NULL for a probation appraisal';
COMMENT ON COLUMN hr.appraisal.template_id IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.contract_id IS 'pii:P1 the contract whose probation is appraised (BR-PPL-094)';
COMMENT ON COLUMN hr.appraisal.goals_status IS 'pii:P1 goal approval by the line manager (hr.APPRAISAL_GOALS)';
COMMENT ON COLUMN hr.appraisal.self_score IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal.manager_score IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal.proposed_rating_code IS 'pii:P2 rating of the manager score before calibration';
COMMENT ON COLUMN hr.appraisal.recommendation IS 'pii:P2 probation recommendation PASS | FAIL';
COMMENT ON COLUMN hr.appraisal.calibration_session_id IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.calibration_reason IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal.calibrated_by IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.calibrated_at IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.finalised_by IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.acknowledged_at IS 'pii:P1 the employee confirmed the final result';
COMMENT ON COLUMN hr.appraisal.employee_comment IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal.probation_decision_id IS 'pii:P1 PROBATION_RESULT decision issued from this appraisal';
COMMENT ON COLUMN hr.appraisal.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.appraisal_type IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.cycle_code IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.period_start IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.period_end IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.score IS 'pii:P2 final (calibrated) score';
COMMENT ON COLUMN hr.appraisal.rating_code IS 'pii:P2 final rating, locked at FINALISED';
COMMENT ON COLUMN hr.appraisal.reviewer_employment_id IS 'pii:P1 the reviewing manager';
COMMENT ON COLUMN hr.appraisal.finalised_at IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal.status IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ calibration session
CREATE TABLE hr.appraisal_calibration_session (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  cycle_id             uuid NOT NULL,
  name                 text NOT NULL,
  org_unit_id          uuid,                                -- -> core.org_unit (soft); NULL = whole cycle
  session_date         date,
  participants         text,
  notes                text,
  status               text NOT NULL DEFAULT 'OPEN',
  closed_at            timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT appraisal_calibration_session_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT appraisal_calibration_session_cycle_fk FOREIGN KEY (tenant_id, cycle_id) REFERENCES hr.appraisal_cycle (tenant_id, id),
  CONSTRAINT appraisal_calibration_session_status_ck CHECK (status IN ('OPEN','CLOSED'))
);
CREATE INDEX appraisal_calibration_session_cycle_ix ON hr.appraisal_calibration_session (tenant_id, cycle_id);
COMMENT ON TABLE hr.appraisal_calibration_session IS 'Calibration session of a cycle (BR-PPL-092).';
COMMENT ON COLUMN hr.appraisal_calibration_session.name IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_calibration_session.session_date IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_calibration_session.participants IS 'pii:P1 names of the calibration panel';
COMMENT ON COLUMN hr.appraisal_calibration_session.notes IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_calibration_session.status IS 'pii:P0';
COMMENT ON COLUMN hr.appraisal_calibration_session.closed_at IS 'pii:P0';

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.appraisal'::regclass AND conname = 'appraisal_calibration_session_fk') THEN
    ALTER TABLE hr.appraisal ADD CONSTRAINT appraisal_calibration_session_fk
      FOREIGN KEY (tenant_id, calibration_session_id) REFERENCES hr.appraisal_calibration_session (tenant_id, id) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.appraisal VALIDATE CONSTRAINT appraisal_calibration_session_fk;

-- ------------------------------------------------------------------------------------------------ goals
CREATE TABLE hr.kpi_goal (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  cycle_id             uuid,                                -- NULL for goals of a probation appraisal
  appraisal_id         uuid,                                -- set for INDIVIDUAL goals
  goal_level           text NOT NULL,                       -- COMPANY | ORG_UNIT | INDIVIDUAL
  org_unit_id          uuid,                                -- -> core.org_unit (soft), ORG_UNIT goals
  parent_goal_id       uuid,                                -- cascade (company -> unit -> person) or objective of a key result
  kpi_id               uuid,
  goal_kind            text NOT NULL DEFAULT 'KPI',         -- KPI | OBJECTIVE | KEY_RESULT
  title                text NOT NULL,
  description          text,
  unit                 text,
  target_value         numeric(19,4),
  actual_value         numeric(19,4),
  weight               numeric(5,2),                        -- % within the goal section of the appraisal
  progress_pct         numeric(5,2),
  sort_order           int NOT NULL DEFAULT 0,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT kpi_goal_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT kpi_goal_cycle_fk FOREIGN KEY (tenant_id, cycle_id) REFERENCES hr.appraisal_cycle (tenant_id, id),
  CONSTRAINT kpi_goal_appraisal_fk FOREIGN KEY (tenant_id, appraisal_id) REFERENCES hr.appraisal (tenant_id, id),
  CONSTRAINT kpi_goal_parent_fk FOREIGN KEY (tenant_id, parent_goal_id) REFERENCES hr.kpi_goal (tenant_id, id),
  CONSTRAINT kpi_goal_kpi_fk FOREIGN KEY (tenant_id, kpi_id) REFERENCES hr.kpi_library (tenant_id, id),
  CONSTRAINT kpi_goal_level_ck CHECK (goal_level IN ('COMPANY','ORG_UNIT','INDIVIDUAL')),
  CONSTRAINT kpi_goal_kind_ck CHECK (goal_kind IN ('KPI','OBJECTIVE','KEY_RESULT')),
  CONSTRAINT kpi_goal_owner_ck CHECK ((goal_level = 'INDIVIDUAL') = (appraisal_id IS NOT NULL)
                                      AND (goal_level <> 'ORG_UNIT' OR org_unit_id IS NOT NULL)),
  CONSTRAINT kpi_goal_weight_ck CHECK (weight IS NULL OR (weight >= 0 AND weight <= 100)),
  CONSTRAINT kpi_goal_progress_ck CHECK (progress_pct IS NULL OR (progress_pct >= 0 AND progress_pct <= 1000))
);
CREATE INDEX kpi_goal_cycle_ix ON hr.kpi_goal (tenant_id, cycle_id);
CREATE INDEX kpi_goal_appraisal_ix ON hr.kpi_goal (tenant_id, appraisal_id) WHERE appraisal_id IS NOT NULL;
CREATE INDEX kpi_goal_parent_ix ON hr.kpi_goal (tenant_id, parent_goal_id) WHERE parent_goal_id IS NOT NULL;
COMMENT ON TABLE hr.kpi_goal IS 'Goals: KPI and OKR, cascaded company -> org unit -> individual (BR-PPL-091).';
COMMENT ON COLUMN hr.kpi_goal.goal_level IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_goal.goal_kind IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_goal.title IS 'pii:P1';
COMMENT ON COLUMN hr.kpi_goal.description IS 'pii:P1';
COMMENT ON COLUMN hr.kpi_goal.unit IS 'pii:P0';
COMMENT ON COLUMN hr.kpi_goal.target_value IS 'pii:P1';
COMMENT ON COLUMN hr.kpi_goal.actual_value IS 'pii:P2';
COMMENT ON COLUMN hr.kpi_goal.weight IS 'pii:P1';
COMMENT ON COLUMN hr.kpi_goal.progress_pct IS 'pii:P2';
COMMENT ON COLUMN hr.kpi_goal.sort_order IS 'pii:P0';

CREATE TABLE hr.kpi_goal_checkin (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  goal_id              uuid NOT NULL,
  checkin_date         date NOT NULL,
  actual_value         numeric(19,4),
  progress_pct         numeric(5,2),
  comment              text,
  recorded_by          uuid,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  CONSTRAINT kpi_goal_checkin_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT kpi_goal_checkin_goal_fk FOREIGN KEY (tenant_id, goal_id) REFERENCES hr.kpi_goal (tenant_id, id),
  CONSTRAINT kpi_goal_checkin_progress_ck CHECK (progress_pct IS NULL OR (progress_pct >= 0 AND progress_pct <= 1000))
);
CREATE INDEX kpi_goal_checkin_goal_ix ON hr.kpi_goal_checkin (tenant_id, goal_id, checkin_date);
COMMENT ON TABLE hr.kpi_goal_checkin IS 'Progress check-in of a goal / key result (OKR review, mid-year review; BR-PPL-091).';
COMMENT ON COLUMN hr.kpi_goal_checkin.checkin_date IS 'pii:P1';
COMMENT ON COLUMN hr.kpi_goal_checkin.actual_value IS 'pii:P2';
COMMENT ON COLUMN hr.kpi_goal_checkin.progress_pct IS 'pii:P2';
COMMENT ON COLUMN hr.kpi_goal_checkin.comment IS 'pii:P2';
COMMENT ON COLUMN hr.kpi_goal_checkin.recorded_by IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ reviews
CREATE TABLE hr.appraisal_review (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  appraisal_id         uuid NOT NULL,
  reviewer_type        text NOT NULL,                       -- SELF | MANAGER | PEER
  reviewer_employment_id uuid,
  goal_scores          jsonb NOT NULL DEFAULT '{}'::jsonb,  -- {"<goal id>": score}
  competency_scores    jsonb NOT NULL DEFAULT '{}'::jsonb,  -- {"<competency code>": score}
  overall_score        numeric(7,3),
  recommendation       text,                                -- probation: PASS | FAIL
  comment              text,
  status               text NOT NULL DEFAULT 'DRAFT',
  submitted_at         timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT appraisal_review_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT appraisal_review_appraisal_fk FOREIGN KEY (tenant_id, appraisal_id) REFERENCES hr.appraisal (tenant_id, id),
  CONSTRAINT appraisal_review_reviewer_fk FOREIGN KEY (tenant_id, reviewer_employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT appraisal_review_type_ck CHECK (reviewer_type IN ('SELF','MANAGER','PEER')),
  CONSTRAINT appraisal_review_status_ck CHECK (status IN ('DRAFT','SUBMITTED')),
  CONSTRAINT appraisal_review_recommendation_ck CHECK (recommendation IS NULL OR recommendation IN ('PASS','FAIL')),
  CONSTRAINT appraisal_review_json_ck CHECK (jsonb_typeof(goal_scores) = 'object' AND jsonb_typeof(competency_scores) = 'object')
);
CREATE UNIQUE INDEX appraisal_review_uq ON hr.appraisal_review
  (tenant_id, appraisal_id, reviewer_type, coalesce(reviewer_employment_id, '00000000-0000-0000-0000-000000000000'::uuid));
CREATE INDEX appraisal_review_reviewer_ix ON hr.appraisal_review (tenant_id, reviewer_employment_id);
COMMENT ON TABLE hr.appraisal_review IS 'Self, manager and optional peer / 360 review of an appraisal (BR-PPL-092).';
COMMENT ON COLUMN hr.appraisal_review.reviewer_type IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal_review.goal_scores IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_review.competency_scores IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_review.overall_score IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_review.recommendation IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_review.comment IS 'pii:P2';
COMMENT ON COLUMN hr.appraisal_review.status IS 'pii:P1';
COMMENT ON COLUMN hr.appraisal_review.submitted_at IS 'pii:P1';

-- ------------------------------------------------------------------------------------------------ RLS + grants
CALL sys.enable_tenant_rls('hr.appraisal_template');
CALL sys.enable_tenant_rls('hr.appraisal_cycle');
CALL sys.enable_tenant_rls('hr.kpi_library');
CALL sys.enable_tenant_rls('hr.appraisal_calibration_session');
CALL sys.enable_tenant_rls('hr.kpi_goal');
CALL sys.enable_tenant_rls('hr.kpi_goal_checkin');
CALL sys.enable_tenant_rls('hr.appraisal_review');
CALL sys.attach_touch_trigger('hr.appraisal_template');
CALL sys.attach_touch_trigger('hr.appraisal_cycle');
CALL sys.attach_touch_trigger('hr.kpi_library');
CALL sys.attach_touch_trigger('hr.appraisal_calibration_session');
CALL sys.attach_touch_trigger('hr.kpi_goal');
CALL sys.attach_touch_trigger('hr.kpi_goal_checkin');
CALL sys.attach_touch_trigger('hr.appraisal_review');
GRANT SELECT, INSERT, UPDATE ON hr.appraisal_template, hr.appraisal_cycle, hr.kpi_library,
  hr.appraisal_calibration_session, hr.kpi_goal, hr.kpi_goal_checkin, hr.appraisal_review TO yhrm_app_hr;
-- goals of a DRAFT appraisal and draft peer reviews may be discarded (service rule)
GRANT DELETE ON hr.kpi_goal, hr.appraisal_review TO yhrm_app_hr;
