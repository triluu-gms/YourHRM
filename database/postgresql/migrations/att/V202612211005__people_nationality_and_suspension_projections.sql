-- att: two People projections for the legally wrong T&A behaviours of the BRD Phase-1 review (2026-12-07 §3.3,
-- decision-log §16 Q12).
--
-- att.ext_hr_person (ATT-005, Labour Code Art. 112(2)): the nationality of a person, latest state, fed by
--   people.EmployeeHired v2 (nationalityCode) and people.PersonalDataChanged (only when changedFields contains
--   nationality_code; null then = cleared), backfilled from People's EmployeeDirectory (PersonSummary.nationalityCode).
--   The holiday resolution of an employee includes the FOREIGNERS rows of its calendar for that nationality.
--
-- att.ext_hr_contract_suspension (ATT-039): contract suspensions of an employment, fed by people.ContractChanged v2
--   SUSPENDED / RESUMED, each carrying [suspendedFrom, suspendedUntil] (both INCLUSIVE; until NULL = open-ended).
--   Daily processing marks those days SUSPENDED (code TH) instead of absent; leave accrual does not count them
--   (Q12 default proposal, [verify-legal]).
--
-- Both: tenant RLS (ENABLE + FORCE), no cross-schema FK (person / employment / suspension ids are soft references),
-- no touch trigger (natural keys without an id column, like att.ext_hr_employment: the handler sets updated_at).
SET lock_timeout = '3s';

CREATE TABLE att.ext_hr_person (
  tenant_id         uuid NOT NULL,
  person_id         uuid NOT NULL,                       -- = hr.person.id (soft)
  nationality_code  char(2),                             -- ISO 3166-1 alpha-2; NULL = not known / cleared
  source            text NOT NULL,                       -- HIRED | PERSONAL_DATA | DIRECTORY
  synced_at         timestamptz NOT NULL DEFAULT now(),
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT ext_hr_person_pk PRIMARY KEY (tenant_id, person_id),
  CONSTRAINT ext_hr_person_source_ck CHECK (source IN ('HIRED','PERSONAL_DATA','DIRECTORY')),
  CONSTRAINT ext_hr_person_nationality_ck CHECK (nationality_code IS NULL OR nationality_code ~ '^[A-Z]{2}$')
);
COMMENT ON TABLE att.ext_hr_person IS
  'Q12 / ATT-005 projection of hr.person (latest state, one row per person): the nationality for the foreign-worker '
  'holidays (Labour Code Art. 112(2)). Fed by people.EmployeeHired v2 / people.PersonalDataChanged, backfilled from '
  'People''s EmployeeDirectory.';
COMMENT ON COLUMN att.ext_hr_person.tenant_id IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_person.person_id IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_person.nationality_code IS 'pii:P1 nationality (not P3; D7 allows it in event payloads)';
COMMENT ON COLUMN att.ext_hr_person.source IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_person.synced_at IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_person.created_at IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_person.updated_at IS 'pii:P0';

CREATE TABLE att.ext_hr_contract_suspension (
  tenant_id         uuid NOT NULL,
  suspension_id     uuid NOT NULL,                       -- = hr.contract_suspension.id (soft)
  employment_id     uuid NOT NULL,                       -- = hr.employment.id (soft)
  person_id         uuid,
  suspended_from    date NOT NULL,                       -- first suspended day, INCLUSIVE
  suspended_until   date,                                -- last suspended day, INCLUSIVE; NULL = open-ended
  suspended_period  daterange GENERATED ALWAYS AS (daterange(suspended_from, suspended_until, '[]')) STORED,
  status            text NOT NULL,                       -- ACTIVE (SUSPENDED received) | ENDED (RESUMED received)
  reason_code       text,                                -- statutory reason code (Art. 30), no detail
  return_date       date,                                -- RESUMED: first day back at work
  synced_at         timestamptz NOT NULL DEFAULT now(),
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT ext_hr_contract_suspension_pk PRIMARY KEY (tenant_id, suspension_id),
  CONSTRAINT ext_hr_contract_suspension_status_ck CHECK (status IN ('ACTIVE','ENDED')),
  CONSTRAINT ext_hr_contract_suspension_period_ck CHECK (suspended_until IS NULL OR suspended_until >= suspended_from)
);
CREATE INDEX ext_hr_contract_suspension_employment_ix
  ON att.ext_hr_contract_suspension (tenant_id, employment_id, suspended_from);
COMMENT ON TABLE att.ext_hr_contract_suspension IS
  'Q12 / ATT-039 projection of hr.contract_suspension from people.ContractChanged v2 SUSPENDED / RESUMED: days in '
  '[suspended_from, suspended_until] are SUSPENDED (not absent) and earn no annual leave [verify-legal].';
COMMENT ON COLUMN att.ext_hr_contract_suspension.tenant_id IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_contract_suspension.suspension_id IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_contract_suspension.employment_id IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.person_id IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.suspended_from IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.suspended_until IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.suspended_period IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.status IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.reason_code IS 'pii:P2 statutory reason (e.g. DETENTION) only, no detail';
COMMENT ON COLUMN att.ext_hr_contract_suspension.return_date IS 'pii:P1';
COMMENT ON COLUMN att.ext_hr_contract_suspension.synced_at IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_contract_suspension.created_at IS 'pii:P0';
COMMENT ON COLUMN att.ext_hr_contract_suspension.updated_at IS 'pii:P0';

CALL sys.enable_tenant_rls('att.ext_hr_person'::regclass);
CALL sys.enable_tenant_rls('att.ext_hr_contract_suspension'::regclass);

GRANT SELECT, INSERT, UPDATE, DELETE ON att.ext_hr_person, att.ext_hr_contract_suspension TO yhrm_app_att;
