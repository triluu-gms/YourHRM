-- att: effective-dated T&A policy sets and their assignment (BR-ATT-083, P2; T&A phase 2 Dev3).
--
--   * att.policy_set         a named, versioned bundle of rules of ONE kind:
--                              TOLERANCE     late / early grace and deduction (BR-ATT-034)
--                              OT_DETECTION  how overtime is found from punches: pre-approval only, detected and
--                                            confirmed, or auto-approved up to N minutes; minimum block and rounding
--                                            (BR-ATT-043)
--                              TOIL          time off in lieu instead of overtime pay: allowed, ratio, expiry and
--                                            what happens to expired hours (BR-ATT-050)
--                            The rules are a JSON object validated by the service (one record type per kind).
--   * att.policy_assignment  which policy set of a kind applies to whom, Pattern A (valid_from / valid_to exclusive):
--                            the TENANT, a LEGAL_ENTITY, an EMPLOYEE_GROUP (People employee category code), an
--                            ORG_UNIT (exact unit: Core publishes no org-tree API yet) or one EMPLOYMENT. On a date the
--                            most specific target wins: EMPLOYMENT > ORG_UNIT > EMPLOYEE_GROUP > LEGAL_ENTITY > TENANT;
--                            an EMPLOYEE_GROUP / ORG_UNIT row may be limited to one legal entity, and then wins over the
--                            same target without one. One assignment per kind x target x date (exclusion constraint).
--                            Without any assignment the phase-1 behaviour applies (shift grace, Core settings per LE).
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.policy_set (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  policy_kind   text NOT NULL,
  code          text NOT NULL,
  name_vi       text NOT NULL,
  name_en       text,
  rules         jsonb NOT NULL DEFAULT '{}'::jsonb,
  status        text NOT NULL DEFAULT 'ACTIVE',
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    uuid,
  version       int NOT NULL DEFAULT 0,
  CONSTRAINT policy_set_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT policy_set_code_uq UNIQUE (tenant_id, policy_kind, code),
  CONSTRAINT policy_set_kind_ck CHECK (policy_kind IN ('TOLERANCE','OT_DETECTION','TOIL')),
  CONSTRAINT policy_set_code_ck CHECK (code ~ '^[A-Z0-9_\-]{1,40}$'),
  CONSTRAINT policy_set_name_ck CHECK (length(btrim(name_vi)) BETWEEN 1 AND 200),
  CONSTRAINT policy_set_rules_ck CHECK (jsonb_typeof(rules) = 'object'),
  CONSTRAINT policy_set_status_ck CHECK (status IN ('ACTIVE','INACTIVE'))
);
COMMENT ON TABLE att.policy_set IS 'T&A policy sets of one kind (BR-ATT-083): tolerance, OT detection, TOIL';
COMMENT ON COLUMN att.policy_set.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.policy_set.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.policy_set.policy_kind IS 'pii:P0 TOLERANCE | OT_DETECTION | TOIL';
COMMENT ON COLUMN att.policy_set.code IS 'pii:P0 tenant code, unique per kind';
COMMENT ON COLUMN att.policy_set.name_vi IS 'pii:P0 name (vi)';
COMMENT ON COLUMN att.policy_set.name_en IS 'pii:P0 name (en)';
COMMENT ON COLUMN att.policy_set.rules IS 'pii:P0 rules of the kind (validated by the service, see PolicyRules)';
COMMENT ON COLUMN att.policy_set.status IS 'pii:P0 ACTIVE | INACTIVE (an inactive set is not resolved)';
COMMENT ON COLUMN att.policy_set.created_at IS 'pii:P0';
COMMENT ON COLUMN att.policy_set.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.policy_set.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.policy_set.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.policy_set.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.policy_set'::regclass);
CALL sys.attach_touch_trigger('att.policy_set'::regclass);
CALL audit.attach_row_audit('att.policy_set'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.policy_set TO yhrm_app_att;

CREATE TABLE att.policy_assignment (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  policy_kind      text NOT NULL,
  policy_set_id    uuid NOT NULL,
  target_type      text NOT NULL,
  legal_entity_id  uuid,                              -- -> core.legal_entity (soft); target or restriction
  org_unit_id      uuid,                              -- -> core.org_unit (soft)
  employee_group   text,                              -- People employee category code
  employment_id    uuid,                              -- -> hr.employment (soft)
  target_key       text GENERATED ALWAYS AS (
                     target_type || '|' || coalesce(legal_entity_id::text, '*') || '|' || coalesce(org_unit_id::text, '*')
                     || '|' || coalesce(employee_group, '*') || '|' || coalesce(employment_id::text, '*')) STORED,
  valid_from       date NOT NULL,
  valid_to         date,                              -- EXCLUSIVE; NULL = open
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT policy_assignment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT policy_assignment_set_fk FOREIGN KEY (tenant_id, policy_set_id) REFERENCES att.policy_set (tenant_id, id),
  CONSTRAINT policy_assignment_kind_ck CHECK (policy_kind IN ('TOLERANCE','OT_DETECTION','TOIL')),
  CONSTRAINT policy_assignment_target_ck CHECK (
       (target_type = 'TENANT'         AND legal_entity_id IS NULL AND org_unit_id IS NULL AND employee_group IS NULL AND employment_id IS NULL)
    OR (target_type = 'LEGAL_ENTITY'   AND legal_entity_id IS NOT NULL AND org_unit_id IS NULL AND employee_group IS NULL AND employment_id IS NULL)
    OR (target_type = 'EMPLOYEE_GROUP' AND employee_group IS NOT NULL AND org_unit_id IS NULL AND employment_id IS NULL)
    OR (target_type = 'ORG_UNIT'       AND org_unit_id IS NOT NULL AND employee_group IS NULL AND employment_id IS NULL)
    OR (target_type = 'EMPLOYMENT'     AND employment_id IS NOT NULL AND legal_entity_id IS NULL AND org_unit_id IS NULL AND employee_group IS NULL)),
  CONSTRAINT policy_assignment_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT policy_assignment_note_ck CHECK (note IS NULL OR length(note) <= 1000),
  CONSTRAINT policy_assignment_ex EXCLUDE USING gist
    (tenant_id WITH =, policy_kind WITH =, target_key WITH =, valid_during WITH &&)
);
CREATE INDEX policy_assignment_set_ix ON att.policy_assignment (tenant_id, policy_set_id);
CREATE INDEX policy_assignment_lookup_ix ON att.policy_assignment (tenant_id, policy_kind, target_type);
COMMENT ON TABLE att.policy_assignment IS
  'Effective-dated assignment of a policy set to tenant / LE / employee group / org unit / employment (BR-ATT-083)';
COMMENT ON COLUMN att.policy_assignment.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.policy_assignment.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.policy_assignment.policy_kind IS 'pii:P0 kind of the set (denormalised for the exclusion)';
COMMENT ON COLUMN att.policy_assignment.policy_set_id IS 'pii:P0 policy set applied';
COMMENT ON COLUMN att.policy_assignment.target_type IS 'pii:P0 TENANT | LEGAL_ENTITY | EMPLOYEE_GROUP | ORG_UNIT | EMPLOYMENT';
COMMENT ON COLUMN att.policy_assignment.legal_entity_id IS 'pii:P0 legal entity (target, or restriction of a group / unit row)';
COMMENT ON COLUMN att.policy_assignment.org_unit_id IS 'pii:P0 org unit (exact unit)';
COMMENT ON COLUMN att.policy_assignment.employee_group IS 'pii:P0 People employee category code';
COMMENT ON COLUMN att.policy_assignment.employment_id IS 'pii:P1 employment (individual assignment)';
COMMENT ON COLUMN att.policy_assignment.target_key IS 'pii:P1 generated target identity for the exclusion constraint';
COMMENT ON COLUMN att.policy_assignment.valid_from IS 'pii:P0 first day';
COMMENT ON COLUMN att.policy_assignment.valid_to IS 'pii:P0 exclusive end, NULL = open';
COMMENT ON COLUMN att.policy_assignment.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN att.policy_assignment.note IS 'pii:P1 why the assignment was made';
COMMENT ON COLUMN att.policy_assignment.created_at IS 'pii:P0';
COMMENT ON COLUMN att.policy_assignment.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.policy_assignment.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.policy_assignment.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.policy_assignment.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.policy_assignment'::regclass);
CALL sys.attach_touch_trigger('att.policy_assignment'::regclass);
CALL audit.attach_row_audit('att.policy_assignment'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON att.policy_assignment TO yhrm_app_att;
