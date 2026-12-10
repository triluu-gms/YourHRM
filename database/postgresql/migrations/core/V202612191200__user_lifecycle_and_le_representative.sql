-- core: People-driven user lifecycle (BR-CORE-030, P-04, US-CORE-031/032) and the legal representative's
-- signature and identity document on the legal entity (BR-CORE-002).
--
-- 1. core.user_employment: the employments a user account was provisioned from (C-07 people.EmployeeHired). A person
--    has one user per tenant; a rehire re-activates it and a concurrent hire adds a row. Each row carries the access
--    plan of its employment (C-08 people.TerminationScheduled): the user is moved to FORMER_EMPLOYEE at
--    access_revocation_at only when no other employment of the user is still live.
-- 2. core.job_tenants(): ids of the tenants Core's scheduled user-lifecycle job runs for (ids only; the job then binds
--    each tenant's context, so RLS applies to all its work), like pay.job_tenants() / att.job_tenants().
-- 3. core.legal_entity_version: the representative's signature image and identity document, effective-dated with the
--    representative's name and title (files in core.document; no ID number is stored, so no P3 column).
SET lock_timeout = '3s';

CREATE TABLE core.user_employment (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id        uuid NOT NULL,                -- -> hr.employment (soft)
  user_account_id      uuid NOT NULL,
  person_id            uuid,                         -- -> hr.person (soft)
  legal_entity_id      uuid NOT NULL,
  hire_type            text NOT NULL,
  hire_date            date NOT NULL,
  status               text NOT NULL,
  access_revocation_at timestamptz,                  -- planned by people.TerminationScheduled
  termination_date     date,
  ended_at             timestamptz,                  -- access of this employment actually ended
  source_event_id      uuid,                         -- last People event applied (diagnostics)
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT user_employment_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT user_employment_employment_uq UNIQUE (tenant_id, employment_id),
  CONSTRAINT user_employment_user_fk FOREIGN KEY (tenant_id, user_account_id)
    REFERENCES core.user_account (tenant_id, id),
  CONSTRAINT user_employment_le_fk FOREIGN KEY (tenant_id, legal_entity_id)
    REFERENCES core.legal_entity (tenant_id, id),
  CONSTRAINT user_employment_hire_type_ck CHECK (hire_type IN ('NEW','REHIRE','CONCURRENT')),
  CONSTRAINT user_employment_status_ck CHECK (status IN ('PREVIEW','ACTIVE','ENDED','CANCELLED')),
  CONSTRAINT user_employment_ended_ck CHECK ((status = 'ENDED') = (ended_at IS NOT NULL))
);
CREATE INDEX user_employment_user_ix ON core.user_employment (tenant_id, user_account_id);
CREATE INDEX user_employment_due_ix ON core.user_employment (tenant_id, access_revocation_at)
  WHERE status IN ('PREVIEW','ACTIVE') AND access_revocation_at IS NOT NULL;

COMMENT ON TABLE core.user_employment IS
  'BR-CORE-030 / P-04: employments a user account was provisioned from, with each one''s access-revocation plan';
COMMENT ON COLUMN core.user_employment.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.id IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.employment_id IS 'pii:P1 soft reference to hr.employment';
COMMENT ON COLUMN core.user_employment.user_account_id IS 'pii:P1';
COMMENT ON COLUMN core.user_employment.person_id IS 'pii:P1 soft reference to hr.person';
COMMENT ON COLUMN core.user_employment.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.hire_type IS 'pii:P1 NEW | REHIRE | CONCURRENT (people.EmployeeHired)';
COMMENT ON COLUMN core.user_employment.hire_date IS 'pii:P1';
COMMENT ON COLUMN core.user_employment.status IS
  'pii:P1 PREVIEW (hire approved, not started) | ACTIVE | ENDED (access revoked) | CANCELLED (hire cancelled)';
COMMENT ON COLUMN core.user_employment.access_revocation_at IS
  'pii:P1 when access of this employment ends (people.TerminationScheduled, default 23:59 of the last working day)';
COMMENT ON COLUMN core.user_employment.termination_date IS 'pii:P1';
COMMENT ON COLUMN core.user_employment.ended_at IS 'pii:P1';
COMMENT ON COLUMN core.user_employment.source_event_id IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.created_at IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.user_employment.version IS 'pii:P0';

CALL sys.enable_tenant_rls('core.user_employment');
CALL sys.attach_touch_trigger('core.user_employment');
CALL audit.attach_row_audit('core.user_employment');
GRANT SELECT, INSERT, UPDATE ON core.user_employment TO yhrm_app_core;

CREATE OR REPLACE FUNCTION core.job_tenants()
RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = core, pg_temp
AS $$
  SELECT tenant_id FROM core.company_group
  UNION
  SELECT DISTINCT tenant_id FROM core.user_account
$$;
REVOKE EXECUTE ON FUNCTION core.job_tenants() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION core.job_tenants() TO yhrm_app_core;
COMMENT ON FUNCTION core.job_tenants() IS
  'Tenant ids for Core''s scheduled user-lifecycle job (ids only, no rows); the job binds each tenant''s context.';

ALTER TABLE core.legal_entity_version
  ADD COLUMN legal_rep_signature_doc_id uuid,
  ADD COLUMN legal_rep_id_doc_id uuid;
COMMENT ON COLUMN core.legal_entity_version.legal_rep_signature_doc_id IS
  'pii:P1 BR-CORE-002: signature image of the legal representative (core.document type LE_REP_SIGNATURE)';
COMMENT ON COLUMN core.legal_entity_version.legal_rep_id_doc_id IS
  'pii:P1 BR-CORE-002: identity document of the legal representative (core.document type LE_REP_ID_DOCUMENT, '
  'RESTRICTED); the reference only, the file holds the P3 content';
