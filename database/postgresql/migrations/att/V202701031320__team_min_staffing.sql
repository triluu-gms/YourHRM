-- att: minimum staffing per org unit for the team absence calendar (BR-ATT-069, T&A phase 2, Dev4).
--
--   * att.team_min_staffing  how many employees of an org unit must be available on a working day, effective-dated
--                            [valid_from, valid_to). The team calendar flags days on which the employees scheduled
--                            minus those on approved leave / business trip fall under it (and, apart, the days on
--                            which the pending requests would make it fall under). Configuration, no personal data.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE att.team_min_staffing (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id    uuid NOT NULL,                       -- -> core.legal_entity (soft), data scope
  org_unit_id        uuid NOT NULL,                       -- -> core.org_unit (soft)
  min_available      int NOT NULL,
  valid_from         date NOT NULL,
  valid_to           date,                                -- exclusive
  valid_during       daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  note               text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT team_min_staffing_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT team_min_staffing_min_ck CHECK (min_available BETWEEN 0 AND 100000),
  CONSTRAINT team_min_staffing_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT team_min_staffing_note_ck CHECK (note IS NULL OR length(note) <= 500),
  CONSTRAINT team_min_staffing_ex EXCLUDE USING gist (tenant_id WITH =, org_unit_id WITH =, valid_during WITH &&)
);
COMMENT ON TABLE att.team_min_staffing IS
  'Minimum employees available per org unit on a working day (BR-ATT-069), effective-dated; checked by the team calendar';
COMMENT ON COLUMN att.team_min_staffing.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.team_min_staffing.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.team_min_staffing.legal_entity_id IS 'pii:P0 legal entity of the org unit (soft reference)';
COMMENT ON COLUMN att.team_min_staffing.org_unit_id IS 'pii:P0 org unit (soft reference)';
COMMENT ON COLUMN att.team_min_staffing.min_available IS 'pii:P0 employees that must be available on a working day';
COMMENT ON COLUMN att.team_min_staffing.valid_from IS 'pii:P0 first day';
COMMENT ON COLUMN att.team_min_staffing.valid_to IS 'pii:P0 first day no longer valid (exclusive), null open';
COMMENT ON COLUMN att.team_min_staffing.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN att.team_min_staffing.note IS 'pii:P0 free note of HR';
COMMENT ON COLUMN att.team_min_staffing.created_at IS 'pii:P0';
COMMENT ON COLUMN att.team_min_staffing.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.team_min_staffing.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.team_min_staffing.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.team_min_staffing.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.team_min_staffing'::regclass);
CALL audit.attach_row_audit('att.team_min_staffing'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON att.team_min_staffing TO yhrm_app_att;
