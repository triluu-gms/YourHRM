-- hr (People P2, Dev1): assignment & organisation tables the frozen baseline lacks.
--
-- * hr.assignment_line            BR-PPL-033/034 terms of a CONCURRENT (kiêm nhiệm) or SECONDMENT (biệt phái) assignment
--                                 line that hr.assignment (bi-temporal, one row per version) has no column for: home /
--                                 host / paying legal entity, cost re-charge flag, optional concurrent-position
--                                 allowance (P2 amount, shown only with hr.compensation.view; never in events).
-- * hr.mass_change_batch / _item  BR-PPL-036, NFR-PPL-004 mass change engine (one change, one effective date, many
--                                 employees; one individual decision per employee; asynchronous, per-row errors), also
--                                 used for the reorg mapping (BR-PPL-039, kind REORG, one batch per Core package).
-- * hr.grade_progression_rule     BR-PPL-042 step-increase interval per grade (People policy; Core's grade catalogue has
--                                 no interval) and hr.grade_progression_extension (postponements, e.g. the discipline
--                                 form "kéo dài thời hạn nâng lương").
-- * hr.timeline_entry             BR-PPL-006 immutable employee timeline: a read model filled by a trigger on
--                                 hr.outbox_event (every People event of the employee, any stream), back-filled here.
--
-- All tenant tables: PK (tenant_id, id), RLS ENABLE + FORCE, row audit, touch trigger on mutable tables, grants to
-- yhrm_app_hr only. Soft references to Core (legal entity, org unit, position, grade, pay component) carry no FK.
SET lock_timeout = '3s';
SET statement_timeout = '120s';

-- ----------------------------------------------------------------------------- assignment lines (BR-PPL-033/034)
CREATE TABLE hr.assignment_line (
  tenant_id                uuid NOT NULL,
  id                       uuid NOT NULL DEFAULT sys.uuid_v7(),
  assignment_key           uuid NOT NULL,
  employment_id            uuid NOT NULL,
  assignment_type          text NOT NULL,
  home_legal_entity_id     uuid NOT NULL,
  host_legal_entity_id     uuid NOT NULL,
  paying_legal_entity_id   uuid NOT NULL,
  cost_recharge            boolean NOT NULL DEFAULT false,
  allowance_component_code text,
  allowance_amount         numeric(19,4),
  allowance_currency_code  text NOT NULL DEFAULT 'VND',
  request_id               uuid,
  created_at               timestamptz NOT NULL DEFAULT now(),
  created_by               uuid,
  updated_at               timestamptz NOT NULL DEFAULT now(),
  updated_by               uuid,
  version                  int NOT NULL DEFAULT 0,
  CONSTRAINT assignment_line_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT assignment_line_key_uq UNIQUE (tenant_id, assignment_key),
  CONSTRAINT assignment_line_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT assignment_line_type_ck CHECK (assignment_type IN ('CONCURRENT','SECONDMENT')),
  CONSTRAINT assignment_line_concurrent_ck CHECK (assignment_type <> 'CONCURRENT'
    OR (host_legal_entity_id = home_legal_entity_id AND paying_legal_entity_id = home_legal_entity_id)),
  CONSTRAINT assignment_line_secondment_ck CHECK (assignment_type <> 'SECONDMENT'
    OR (host_legal_entity_id <> home_legal_entity_id AND allowance_amount IS NULL)),
  CONSTRAINT assignment_line_paying_ck CHECK (paying_legal_entity_id IN (home_legal_entity_id, host_legal_entity_id)),
  CONSTRAINT assignment_line_allowance_ck CHECK (allowance_amount IS NULL OR allowance_amount >= 0)
);
CREATE INDEX assignment_line_employment_ix ON hr.assignment_line (tenant_id, employment_id);
COMMENT ON TABLE hr.assignment_line IS
  'BR-PPL-033/034 terms of a CONCURRENT / SECONDMENT line of hr.assignment (by assignment_key); versions stay in hr.assignment.';
COMMENT ON COLUMN hr.assignment_line.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.assignment_line.id IS 'pii:P0';
COMMENT ON COLUMN hr.assignment_line.assignment_key IS 'pii:P0 line identity in hr.assignment';
COMMENT ON COLUMN hr.assignment_line.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.assignment_line.assignment_type IS 'pii:P0 CONCURRENT | SECONDMENT';
COMMENT ON COLUMN hr.assignment_line.home_legal_entity_id IS 'pii:P0 -> core.legal_entity (soft): employer of the employment';
COMMENT ON COLUMN hr.assignment_line.host_legal_entity_id IS 'pii:P0 -> core.legal_entity (soft): where the work is done';
COMMENT ON COLUMN hr.assignment_line.paying_legal_entity_id IS 'pii:P0 -> core.legal_entity (soft): who pays (home or host)';
COMMENT ON COLUMN hr.assignment_line.cost_recharge IS 'pii:P0 secondment cost re-charged to the host (BR-PPL-034)';
COMMENT ON COLUMN hr.assignment_line.allowance_component_code IS 'pii:P0 -> pay component (soft): concurrent-position allowance';
COMMENT ON COLUMN hr.assignment_line.allowance_amount IS 'pii:P2 concurrent-position allowance per month (X-01 plaintext, compensation permission)';
COMMENT ON COLUMN hr.assignment_line.allowance_currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.assignment_line.request_id IS 'pii:P0 job-change request (proposal) that created the line';
COMMENT ON COLUMN hr.assignment_line.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.assignment_line.created_by IS 'pii:P1';
COMMENT ON COLUMN hr.assignment_line.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.assignment_line.updated_by IS 'pii:P1';
COMMENT ON COLUMN hr.assignment_line.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- mass change (BR-PPL-036/039)
CREATE TABLE hr.mass_change_batch (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  kind                  text NOT NULL DEFAULT 'MASS_CHANGE',
  title                 text NOT NULL,
  reason_code           text NOT NULL,
  effective_date        date NOT NULL,
  template              jsonb NOT NULL DEFAULT '{}'::jsonb,
  signatory_name        text,
  signatory_title       text,
  comment               text,
  status                text NOT NULL DEFAULT 'DRAFT',
  workflow_instance_id  uuid,
  reorg_package_id      uuid,
  reorg_package_code    text,
  total_count           int NOT NULL DEFAULT 0,
  applied_count         int NOT NULL DEFAULT 0,
  failed_count          int NOT NULL DEFAULT 0,
  skipped_count         int NOT NULL DEFAULT 0,
  run_count             int NOT NULL DEFAULT 0,
  started_at            timestamptz,
  finished_at           timestamptz,
  submitted_by          uuid,
  created_at            timestamptz NOT NULL DEFAULT now(),
  created_by            uuid,
  updated_at            timestamptz NOT NULL DEFAULT now(),
  updated_by            uuid,
  version               int NOT NULL DEFAULT 0,
  CONSTRAINT mass_change_batch_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT mass_change_batch_kind_ck CHECK (kind IN ('MASS_CHANGE','REORG')),
  CONSTRAINT mass_change_batch_status_ck CHECK (status IN ('DRAFT','PENDING_APPROVAL','APPROVED','RUNNING',
    'COMPLETED','COMPLETED_WITH_ERRORS','REJECTED','CANCELLED')),
  CONSTRAINT mass_change_batch_template_ck CHECK (jsonb_typeof(template) = 'object'),
  CONSTRAINT mass_change_batch_reorg_ck CHECK ((kind = 'REORG') = (reorg_package_id IS NOT NULL)),
  CONSTRAINT mass_change_batch_counts_ck CHECK (total_count >= 0 AND applied_count >= 0 AND failed_count >= 0
    AND skipped_count >= 0)
);
CREATE UNIQUE INDEX mass_change_batch_reorg_uq ON hr.mass_change_batch (tenant_id, reorg_package_id)
  WHERE reorg_package_id IS NOT NULL;
CREATE INDEX mass_change_batch_status_ix ON hr.mass_change_batch (tenant_id, status, created_at);
COMMENT ON TABLE hr.mass_change_batch IS
  'BR-PPL-036 / NFR-PPL-004 a mass change (or BR-PPL-039 reorg mapping run): one change and effective date for many employees.';
COMMENT ON COLUMN hr.mass_change_batch.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.id IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.kind IS 'pii:P0 MASS_CHANGE | REORG';
COMMENT ON COLUMN hr.mass_change_batch.title IS 'pii:P1 no personal data';
COMMENT ON COLUMN hr.mass_change_batch.reason_code IS 'pii:P0 job-change reason (BR-PPL-032)';
COMMENT ON COLUMN hr.mass_change_batch.effective_date IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.template IS 'pii:P1 assignment attributes set on every employee (ids only)';
COMMENT ON COLUMN hr.mass_change_batch.signatory_name IS 'pii:P1 decision signatory';
COMMENT ON COLUMN hr.mass_change_batch.signatory_title IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.comment IS 'pii:P1 no personal data';
COMMENT ON COLUMN hr.mass_change_batch.status IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.workflow_instance_id IS 'pii:P0 -> core.workflow_instance (soft)';
COMMENT ON COLUMN hr.mass_change_batch.reorg_package_id IS 'pii:P0 -> core reorg package (soft), REORG only';
COMMENT ON COLUMN hr.mass_change_batch.reorg_package_code IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.total_count IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.applied_count IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.failed_count IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.skipped_count IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.run_count IS 'pii:P0 executions (first run + re-runs of failed rows)';
COMMENT ON COLUMN hr.mass_change_batch.started_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.finished_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.submitted_by IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_batch.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.created_by IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_batch.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_batch.updated_by IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_batch.version IS 'pii:P0';

CREATE TABLE hr.mass_change_item (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  batch_id        uuid NOT NULL,
  employment_id   uuid NOT NULL,
  target          jsonb NOT NULL DEFAULT '{}'::jsonb,
  external_ref    uuid,
  status          text NOT NULL DEFAULT 'PENDING',
  error_code      text,
  error_message   text,
  assignment_id   uuid,
  decision_id     uuid,
  attempts        int NOT NULL DEFAULT 0,
  processed_at    timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT mass_change_item_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT mass_change_item_batch_fk FOREIGN KEY (tenant_id, batch_id) REFERENCES hr.mass_change_batch (tenant_id, id),
  CONSTRAINT mass_change_item_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT mass_change_item_uq UNIQUE (tenant_id, batch_id, employment_id),
  CONSTRAINT mass_change_item_status_ck CHECK (status IN ('PENDING','APPLIED','FAILED','SKIPPED')),
  CONSTRAINT mass_change_item_target_ck CHECK (jsonb_typeof(target) = 'object')
);
CREATE INDEX mass_change_item_batch_ix ON hr.mass_change_item (tenant_id, batch_id, status);
COMMENT ON TABLE hr.mass_change_item IS
  'BR-PPL-036/039 one employee of a mass change: outcome per row (fix list of the reorg mapping).';
COMMENT ON COLUMN hr.mass_change_item.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.id IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.batch_id IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_item.target IS 'pii:P1 per-employee attribute overrides (ids only, e.g. reorg target unit / position)';
COMMENT ON COLUMN hr.mass_change_item.external_ref IS 'pii:P0 Core reorg employee-mapping id (soft), REORG only';
COMMENT ON COLUMN hr.mass_change_item.status IS 'pii:P0 PENDING | APPLIED | FAILED | SKIPPED';
COMMENT ON COLUMN hr.mass_change_item.error_code IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.error_message IS 'pii:P1 no personal data (ids / codes)';
COMMENT ON COLUMN hr.mass_change_item.assignment_id IS 'pii:P0 hr.assignment version created';
COMMENT ON COLUMN hr.mass_change_item.decision_id IS 'pii:P0 individual decision issued';
COMMENT ON COLUMN hr.mass_change_item.attempts IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.processed_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.created_by IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_item.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.mass_change_item.updated_by IS 'pii:P1';
COMMENT ON COLUMN hr.mass_change_item.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- grade progression (BR-PPL-042)
CREATE TABLE hr.grade_progression_rule (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  grade_id         uuid NOT NULL,
  interval_months  smallint NOT NULL,
  next_grade_id    uuid,
  valid_from       date NOT NULL,
  valid_to         date,
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT grade_progression_rule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT grade_progression_rule_interval_ck CHECK (interval_months BETWEEN 1 AND 240),
  CONSTRAINT grade_progression_rule_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT grade_progression_rule_next_ck CHECK (next_grade_id IS NULL OR next_grade_id <> grade_id),
  CONSTRAINT grade_progression_rule_ex EXCLUDE USING gist
    (tenant_id WITH =, grade_id WITH =, valid_during WITH &&)
);
COMMENT ON TABLE hr.grade_progression_rule IS
  'BR-PPL-042 step-increase interval of a grade (Pattern A); next_grade_id = the grade reached (null: same structure, HR picks).';
COMMENT ON COLUMN hr.grade_progression_rule.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.id IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.grade_id IS 'pii:P0 -> core.grade (soft)';
COMMENT ON COLUMN hr.grade_progression_rule.interval_months IS 'pii:P0 months in the grade before the next step';
COMMENT ON COLUMN hr.grade_progression_rule.next_grade_id IS 'pii:P0 -> core.grade (soft)';
COMMENT ON COLUMN hr.grade_progression_rule.valid_from IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.valid_to IS 'pii:P0 exclusive';
COMMENT ON COLUMN hr.grade_progression_rule.valid_during IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.note IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.created_by IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_rule.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_rule.updated_by IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_rule.version IS 'pii:P0';

CREATE TABLE hr.grade_progression_extension (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id     uuid NOT NULL,
  extension_months  smallint NOT NULL,
  effective_date    date NOT NULL,
  source_type       text NOT NULL DEFAULT 'MANUAL',
  source_ref        uuid,
  reason            text NOT NULL,
  status            text NOT NULL DEFAULT 'ACTIVE',
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT grade_progression_extension_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT grade_progression_extension_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT grade_progression_extension_months_ck CHECK (extension_months BETWEEN 1 AND 60),
  CONSTRAINT grade_progression_extension_source_ck CHECK (source_type IN ('MANUAL','DISCIPLINE')),
  CONSTRAINT grade_progression_extension_status_ck CHECK (status IN ('ACTIVE','CANCELLED'))
);
CREATE INDEX grade_progression_extension_employment_ix ON hr.grade_progression_extension (tenant_id, employment_id);
CREATE UNIQUE INDEX grade_progression_extension_source_uq ON hr.grade_progression_extension (tenant_id, source_type, source_ref)
  WHERE source_ref IS NOT NULL AND status = 'ACTIVE';
COMMENT ON TABLE hr.grade_progression_extension IS
  'BR-PPL-042 postponement of the next step increase (discipline "kéo dài thời hạn nâng lương" or a manual HR entry).';
COMMENT ON COLUMN hr.grade_progression_extension.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_extension.id IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_extension.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_extension.extension_months IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_extension.effective_date IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_extension.source_type IS 'pii:P0 MANUAL | DISCIPLINE';
COMMENT ON COLUMN hr.grade_progression_extension.source_ref IS 'pii:P0 e.g. hr.discipline_case id (soft, Dev3)';
COMMENT ON COLUMN hr.grade_progression_extension.reason IS 'pii:P2 may describe a disciplinary measure';
COMMENT ON COLUMN hr.grade_progression_extension.status IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_extension.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_extension.created_by IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_extension.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.grade_progression_extension.updated_by IS 'pii:P1';
COMMENT ON COLUMN hr.grade_progression_extension.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- employee timeline (BR-PPL-006)
CREATE TABLE hr.timeline_entry (
  tenant_id             uuid NOT NULL,
  id                    uuid NOT NULL DEFAULT sys.uuid_v7(),
  outbox_event_id       uuid NOT NULL,
  person_id             uuid,
  employment_id         uuid,
  legal_entity_id       uuid,
  category              text NOT NULL,
  event_type            text NOT NULL,
  effective_date        date,
  recorded_at           timestamptz NOT NULL,
  actor_user_id         uuid,
  source_document_kind  text,
  source_document_id    uuid,
  is_retro              boolean NOT NULL DEFAULT false,
  summary               jsonb NOT NULL DEFAULT '{}'::jsonb,
  CONSTRAINT timeline_entry_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT timeline_entry_event_uq UNIQUE (tenant_id, outbox_event_id),
  CONSTRAINT timeline_entry_category_ck CHECK (category IN ('HIRE','ASSIGNMENT','SALARY','CONTRACT','SUSPENSION',
    'DISCIPLINE','REWARD','APPRAISAL','TRAINING','SEPARATION','PERSONAL','OTHER'))
);
CREATE INDEX timeline_entry_person_ix ON hr.timeline_entry (tenant_id, person_id, effective_date DESC, recorded_at DESC);
CREATE INDEX timeline_entry_employment_ix ON hr.timeline_entry (tenant_id, employment_id, effective_date DESC);
COMMENT ON TABLE hr.timeline_entry IS
  'BR-PPL-006 immutable employee timeline built from hr.outbox_event (trigger); salary amounts are not copied.';
COMMENT ON COLUMN hr.timeline_entry.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.id IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.outbox_event_id IS 'pii:P0 hr.outbox_event id (source event)';
COMMENT ON COLUMN hr.timeline_entry.person_id IS 'pii:P1';
COMMENT ON COLUMN hr.timeline_entry.employment_id IS 'pii:P1';
COMMENT ON COLUMN hr.timeline_entry.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.category IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.event_type IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.effective_date IS 'pii:P1';
COMMENT ON COLUMN hr.timeline_entry.recorded_at IS 'pii:P0 entry date (when the change was recorded)';
COMMENT ON COLUMN hr.timeline_entry.actor_user_id IS 'pii:P1 who made the change (app.user_id)';
COMMENT ON COLUMN hr.timeline_entry.source_document_kind IS 'pii:P0 DECISION | APPENDIX | CONTRACT | DOCUMENT';
COMMENT ON COLUMN hr.timeline_entry.source_document_id IS 'pii:P0 source document id (soft)';
COMMENT ON COLUMN hr.timeline_entry.is_retro IS 'pii:P0';
COMMENT ON COLUMN hr.timeline_entry.summary IS 'pii:P1 event payload without amounts (no P3 by D7)';

-- Category of a People event type on the timeline; NULL = not shown (technical events).
CREATE OR REPLACE FUNCTION hr.timeline_category(p_event_type text)
RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$
  SELECT CASE
    WHEN p_event_type IN ('people.EmployeeHired','people.HireCancelled','people.SeniorityRecognised') THEN 'HIRE'
    WHEN p_event_type IN ('people.AssignmentChanged','people.AssignmentChangeCancelled',
                          'people.TemporaryTransferChanged','people.SecondmentChanged',
                          'people.ConcurrentAssignmentChanged','people.EmploymentChanged',
                          'people.PrimaryEmploymentChanged') THEN 'ASSIGNMENT'
    WHEN p_event_type IN ('people.SalaryChanged') THEN 'SALARY'
    WHEN p_event_type IN ('people.ContractChanged','people.ProbationCompleted') THEN 'CONTRACT'
    WHEN p_event_type ILIKE 'people.%Suspen%' THEN 'SUSPENSION'
    WHEN p_event_type ILIKE 'people.Disciplin%' THEN 'DISCIPLINE'
    WHEN p_event_type ILIKE 'people.Reward%' THEN 'REWARD'
    WHEN p_event_type ILIKE 'people.Appraisal%' THEN 'APPRAISAL'
    WHEN p_event_type ILIKE 'people.Training%' THEN 'TRAINING'
    WHEN p_event_type IN ('people.TerminationScheduled','people.EmployeeTerminated',
                          'people.TerminationCancelled') THEN 'SEPARATION'
    WHEN p_event_type IN ('people.PersonalDataChanged','people.DependantChanged','people.BankAccountChanged',
                          'people.SpecialStatusChanged','people.PersonsMerged') THEN 'PERSONAL'
    ELSE NULL
  END
$$;

-- The timeline row of an outbox event (NULL when the event is not shown). Amounts (salary, allowances) are left out.
CREATE OR REPLACE FUNCTION hr.timeline_insert(p hr.outbox_event, p_actor uuid)
RETURNS void LANGUAGE plpgsql
AS $$
DECLARE
  cat text := hr.timeline_category(p.event_type);
  doc_kind text;
  doc_id uuid;
  summary jsonb;
BEGIN
  IF cat IS NULL THEN
    RETURN;
  END IF;
  IF p.event_type = 'people.ContractChanged' AND coalesce(p.payload ->> 'subtype', p.payload ->> 'status', '')
       IN ('SUSPENDED','RESUMED') THEN
    cat := 'SUSPENSION';
  END IF;
  IF p.payload ? 'decisionId' AND p.payload ->> 'decisionId' IS NOT NULL THEN
    doc_kind := 'DECISION'; doc_id := (p.payload ->> 'decisionId')::uuid;
  ELSIF p.payload ? 'contractAppendixId' AND p.payload ->> 'contractAppendixId' IS NOT NULL THEN
    doc_kind := 'APPENDIX'; doc_id := (p.payload ->> 'contractAppendixId')::uuid;
  ELSIF p.payload ? 'contractId' AND p.payload ->> 'contractId' IS NOT NULL THEN
    doc_kind := 'CONTRACT'; doc_id := (p.payload ->> 'contractId')::uuid;
  ELSIF p.payload ? 'documentId' AND p.payload ->> 'documentId' IS NOT NULL THEN
    doc_kind := 'DOCUMENT'; doc_id := (p.payload ->> 'documentId')::uuid;
  END IF;
  SELECT coalesce(jsonb_object_agg(k, v), '{}'::jsonb) INTO summary
    FROM jsonb_each(p.payload) AS e(k, v)
   WHERE k NOT ILIKE '%amount%' AND k NOT ILIKE '%allowance%' AND k NOT IN ('tenantId');
  INSERT INTO hr.timeline_entry (tenant_id, outbox_event_id, person_id, employment_id, legal_entity_id, category,
                                 event_type, effective_date, recorded_at, actor_user_id, source_document_kind,
                                 source_document_id, is_retro, summary)
  VALUES (p.tenant_id, p.id, p.person_id, p.employment_id, p.legal_entity_id, cat, p.event_type, p.effective_date,
          p.created_at, p_actor, doc_kind, doc_id, p.is_retro, summary)
  ON CONFLICT (tenant_id, outbox_event_id) DO NOTHING;
END $$;

CREATE OR REPLACE FUNCTION hr.tg_timeline_from_outbox()
RETURNS trigger LANGUAGE plpgsql
AS $$
BEGIN
  PERFORM hr.timeline_insert(NEW, sys.current_user_id());
  RETURN NEW;
END $$;

CREATE TRIGGER trg_timeline_from_outbox AFTER INSERT ON hr.outbox_event
  FOR EACH ROW EXECUTE FUNCTION hr.tg_timeline_from_outbox();

-- Back-fill: every event already in the outbox (actor unknown for them).
SELECT hr.timeline_insert(o, NULL) FROM hr.outbox_event o ORDER BY o.created_at;

-- ----------------------------------------------------------------------------- RLS, audit, touch, guards, grants
CALL sys.enable_tenant_rls('hr.assignment_line'::regclass);
CALL sys.enable_tenant_rls('hr.mass_change_batch'::regclass);
CALL sys.enable_tenant_rls('hr.mass_change_item'::regclass);
CALL sys.enable_tenant_rls('hr.grade_progression_rule'::regclass);
CALL sys.enable_tenant_rls('hr.grade_progression_extension'::regclass);
CALL sys.enable_tenant_rls('hr.timeline_entry'::regclass);

CALL audit.attach_row_audit('hr.assignment_line'::regclass);
CALL audit.attach_row_audit('hr.mass_change_batch'::regclass);
CALL audit.attach_row_audit('hr.grade_progression_rule'::regclass);
CALL audit.attach_row_audit('hr.grade_progression_extension'::regclass);

CALL sys.attach_touch_trigger('hr.assignment_line'::regclass);
CALL sys.attach_touch_trigger('hr.mass_change_batch'::regclass);
CALL sys.attach_touch_trigger('hr.mass_change_item'::regclass);
CALL sys.attach_touch_trigger('hr.grade_progression_rule'::regclass);
CALL sys.attach_touch_trigger('hr.grade_progression_extension'::regclass);

-- the timeline is immutable (BR-PPL-006): no UPDATE, DELETE only by the tenant purge (D9)
CREATE TRIGGER trg_timeline_entry_append_only BEFORE UPDATE OR DELETE ON hr.timeline_entry
  FOR EACH ROW EXECUTE FUNCTION hr.tg_append_only();

GRANT SELECT, INSERT, UPDATE ON hr.assignment_line, hr.mass_change_batch, hr.mass_change_item,
  hr.grade_progression_rule, hr.grade_progression_extension TO yhrm_app_hr;
GRANT SELECT, INSERT ON hr.timeline_entry TO yhrm_app_hr;
GRANT DELETE ON hr.mass_change_item TO yhrm_app_hr;
