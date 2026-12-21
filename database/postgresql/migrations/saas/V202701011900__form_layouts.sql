-- saas: no-code customisation of standard forms (BR-SAAS-028): field order, hidden fields, vi/en labels and sections
-- of a form the modules declare (frontend form definitions, key like people.family_member). Versioned: one DRAFT and
-- one PUBLISHED version per form at most; publishing supersedes the previous version; reverting publishes a copy of an
-- older version (reverted_from), so nothing is ever rewritten. An empty layout ({}) is the module's default form.
-- The layout is presentation only: the owning module's validation stays authoritative (a hidden field the module
-- requires is still required by its API; the editor does not let the admin hide a field the definition locks).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.form_layout_version (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  form_key       text        NOT NULL,
  version        integer     NOT NULL,
  status         text        NOT NULL,
  layout         jsonb       NOT NULL DEFAULT '{}'::jsonb,
  note           text,
  reverted_from  integer,
  created_at     timestamptz NOT NULL DEFAULT now(),
  created_by     uuid,
  published_at   timestamptz,
  published_by   uuid,
  CONSTRAINT form_layout_version_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT form_layout_version_uq UNIQUE (tenant_id, form_key, version),
  CONSTRAINT form_layout_version_key_ck CHECK (form_key ~ '^[a-z][a-z0-9_]*(\.[a-z0-9_]+)+$' AND length(form_key) <= 100),
  CONSTRAINT form_layout_version_status_ck CHECK (status IN ('DRAFT','PUBLISHED','SUPERSEDED')),
  CONSTRAINT form_layout_version_no_ck CHECK (version >= 1),
  CONSTRAINT form_layout_version_layout_ck CHECK (jsonb_typeof(layout) = 'object' AND pg_column_size(layout) <= 65536),
  CONSTRAINT form_layout_version_note_ck CHECK (note IS NULL OR length(note) <= 500),
  CONSTRAINT form_layout_version_published_ck CHECK ((status = 'DRAFT') = (published_at IS NULL))
);
CREATE UNIQUE INDEX form_layout_version_draft_uq ON saas.form_layout_version (tenant_id, form_key)
  WHERE status = 'DRAFT';
CREATE UNIQUE INDEX form_layout_version_published_uq ON saas.form_layout_version (tenant_id, form_key)
  WHERE status = 'PUBLISHED';
COMMENT ON TABLE saas.form_layout_version IS '[T] Versioned no-code layout of a standard form (BR-SAAS-028).';
COMMENT ON COLUMN saas.form_layout_version.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.form_layout_version.id IS 'pii:P0';
COMMENT ON COLUMN saas.form_layout_version.form_key IS 'pii:P0 module form key, e.g. people.family_member';
COMMENT ON COLUMN saas.form_layout_version.version IS 'pii:P0 1, 2, ... per form';
COMMENT ON COLUMN saas.form_layout_version.status IS 'pii:P0 DRAFT | PUBLISHED | SUPERSEDED';
COMMENT ON COLUMN saas.form_layout_version.layout IS 'pii:P0 sections / fields: order, hidden, labels (no data values)';
COMMENT ON COLUMN saas.form_layout_version.note IS 'pii:P0 what changed (free text, no personal data expected)';
COMMENT ON COLUMN saas.form_layout_version.reverted_from IS 'pii:P0 the older version this one restores';
COMMENT ON COLUMN saas.form_layout_version.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.form_layout_version.created_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.form_layout_version.published_at IS 'pii:P0';
COMMENT ON COLUMN saas.form_layout_version.published_by IS 'pii:P1 core.user_account (soft)';
CALL sys.enable_tenant_rls('saas.form_layout_version'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.form_layout_version TO yhrm_app_saas;
