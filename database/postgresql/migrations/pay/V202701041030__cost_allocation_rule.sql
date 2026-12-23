-- pay: cost allocation of the employee cost to cost centres / projects for the GL (BR-PAY-114, Payroll phase 2, Dev1).
--
--   * pay.cost_allocation_rule   how an employee's cost (gross + employer contributions + KPCĐ) is split: PERCENT
--                                (splits jsonb [{costCentreId, projectId, pct}], summing to 100) or PROJECT_TIME (by
--                                the project hours of the period). Scope: one employment, else an org unit, else the
--                                legal entity; effective-dated [valid_from, valid_to), no overlap per scope.
--                                No rule = the default cost centre from People/Core (Phase 1 behaviour).
--   * pay.cost_allocation_hours  project hours per employment x month x target, entered or imported until T&A
--                                delivers them (IF-PAY-C-26); source MANUAL | ATT.
--   pay.cost_allocation (baseline, P2) receives the allocation of a run; the GL journal then splits each cost line.
-- Expand only: two new tables; nothing changes for runs without an allocation.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.cost_allocation_rule (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid NOT NULL,                                -- soft core.legal_entity
  org_unit_id      uuid,                                         -- soft core.org_unit
  employment_id    uuid,                                         -- soft hr.employment
  scope_key        text GENERATED ALWAYS AS (legal_entity_id::text || '|' || coalesce(org_unit_id::text, '') || '|'
                     || coalesce(employment_id::text, '')) STORED,
  basis            text NOT NULL,
  splits           jsonb NOT NULL DEFAULT '[]'::jsonb,
  valid_from       date NOT NULL,
  valid_to         date,                                         -- exclusive
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT cost_allocation_rule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT cost_allocation_rule_basis_ck CHECK (basis IN ('PERCENT','PROJECT_TIME')),
  CONSTRAINT cost_allocation_rule_splits_ck CHECK (jsonb_typeof(splits) = 'array'
    AND (basis <> 'PERCENT' OR jsonb_array_length(splits) > 0)),
  CONSTRAINT cost_allocation_rule_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT cost_allocation_rule_ex EXCLUDE USING gist (tenant_id WITH =, scope_key WITH =, valid_during WITH &&)
);
COMMENT ON TABLE pay.cost_allocation_rule IS
  'How an employee cost is split to cost centres / projects (BR-PAY-114): PERCENT splits or PROJECT_TIME';
COMMENT ON COLUMN pay.cost_allocation_rule.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.cost_allocation_rule.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.cost_allocation_rule.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.cost_allocation_rule.org_unit_id IS 'pii:P0 org unit (soft reference), null = whole legal entity';
COMMENT ON COLUMN pay.cost_allocation_rule.employment_id IS 'pii:P1 employment (soft reference), null = not per employee';
COMMENT ON COLUMN pay.cost_allocation_rule.scope_key IS 'pii:P1 generated: legal entity | org unit | employment';
COMMENT ON COLUMN pay.cost_allocation_rule.basis IS 'pii:P0 PERCENT | PROJECT_TIME';
COMMENT ON COLUMN pay.cost_allocation_rule.splits IS 'pii:P0 PERCENT: [{costCentreId, projectId, pct}] summing to 100';
COMMENT ON COLUMN pay.cost_allocation_rule.valid_from IS 'pii:P0 first day';
COMMENT ON COLUMN pay.cost_allocation_rule.valid_to IS 'pii:P0 first day no longer valid (exclusive), null open';
COMMENT ON COLUMN pay.cost_allocation_rule.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN pay.cost_allocation_rule.note IS 'pii:P1 free text';
COMMENT ON COLUMN pay.cost_allocation_rule.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.cost_allocation_rule.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.cost_allocation_rule.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.cost_allocation_rule.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.cost_allocation_rule.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('pay.cost_allocation_rule'::regclass);
CALL audit.attach_row_audit('pay.cost_allocation_rule'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.cost_allocation_rule TO yhrm_app_pay;

CREATE TABLE pay.cost_allocation_hours (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id    uuid NOT NULL,                                -- soft hr.employment
  period_month     sys.month_date NOT NULL,
  cost_centre_id   uuid,                                         -- soft core
  project_id       uuid,                                         -- soft core
  target_key       text GENERATED ALWAYS AS (coalesce(cost_centre_id::text, '') || '|'
                     || coalesce(project_id::text, '')) STORED,
  hours            numeric(9,2) NOT NULL,
  source           text NOT NULL DEFAULT 'MANUAL',
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT cost_allocation_hours_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT cost_allocation_hours_uq UNIQUE (tenant_id, employment_id, period_month, target_key),
  CONSTRAINT cost_allocation_hours_target_ck CHECK (cost_centre_id IS NOT NULL OR project_id IS NOT NULL),
  CONSTRAINT cost_allocation_hours_hours_ck CHECK (hours > 0 AND hours <= 744),
  CONSTRAINT cost_allocation_hours_source_ck CHECK (source IN ('MANUAL','ATT'))
);
COMMENT ON TABLE pay.cost_allocation_hours IS
  'Project hours per employment and month for the PROJECT_TIME cost allocation (BR-PAY-114, IF-PAY-C-26)';
COMMENT ON COLUMN pay.cost_allocation_hours.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.cost_allocation_hours.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.cost_allocation_hours.employment_id IS 'pii:P1 employment (soft reference)';
COMMENT ON COLUMN pay.cost_allocation_hours.period_month IS 'pii:P0 first day of the month';
COMMENT ON COLUMN pay.cost_allocation_hours.cost_centre_id IS 'pii:P0 cost centre (soft reference)';
COMMENT ON COLUMN pay.cost_allocation_hours.project_id IS 'pii:P0 project (soft reference)';
COMMENT ON COLUMN pay.cost_allocation_hours.target_key IS 'pii:P0 generated: cost centre | project';
COMMENT ON COLUMN pay.cost_allocation_hours.hours IS 'pii:P1 hours worked on the target in the month';
COMMENT ON COLUMN pay.cost_allocation_hours.source IS 'pii:P0 MANUAL | ATT';
COMMENT ON COLUMN pay.cost_allocation_hours.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.cost_allocation_hours.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.cost_allocation_hours.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.cost_allocation_hours.updated_by IS 'pii:P1 user account';

CALL sys.enable_tenant_rls('pay.cost_allocation_hours'::regclass);
CALL audit.attach_row_audit('pay.cost_allocation_hours'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.cost_allocation_hours TO yhrm_app_pay;

-- a run's allocation is replaced when it is allocated again (before its GL journal is exported)
GRANT DELETE ON pay.cost_allocation TO yhrm_app_pay;
