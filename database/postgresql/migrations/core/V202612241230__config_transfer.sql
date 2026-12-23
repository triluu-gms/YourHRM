-- core (Dev3 core-p2): export / import of tenant configuration between environments of the same tenant
-- (NFR-CORE-013, e.g. UAT -> PROD). The bundle itself is returned to the caller (JSON); the database keeps the
-- history: who exported / imported what, the bundle checksum and the per-section result.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.config_transfer (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  direction        text NOT NULL,
  sections         text[] NOT NULL,
  format_version   int NOT NULL,
  source_env       text,
  bundle_sha256    text NOT NULL,
  dry_run          boolean NOT NULL DEFAULT false,
  summary          jsonb NOT NULL DEFAULT '{}'::jsonb,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT config_transfer_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT config_transfer_direction_ck CHECK (direction IN ('EXPORT','IMPORT')),
  CONSTRAINT config_transfer_sha_ck CHECK (bundle_sha256 ~ '^[0-9a-f]{64}$')
);
CREATE INDEX config_transfer_created_ix ON core.config_transfer (tenant_id, created_at);
COMMENT ON TABLE core.config_transfer IS 'NFR-CORE-013: history of configuration exports and imports';
COMMENT ON COLUMN core.config_transfer.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.id IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.direction IS 'pii:P0 EXPORT | IMPORT';
COMMENT ON COLUMN core.config_transfer.sections IS 'pii:P0 ROLES, SOD_RULES, NOTIFICATION_TEMPLATES, SETTINGS, SEQUENCES, CODE_LISTS, CUSTOM_FIELDS, WORKFLOW_DEFINITIONS';
COMMENT ON COLUMN core.config_transfer.format_version IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.source_env IS 'pii:P0 label of the environment the bundle came from';
COMMENT ON COLUMN core.config_transfer.bundle_sha256 IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.dry_run IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.summary IS 'pii:P0 per section: created / updated / unchanged / skipped counts';
COMMENT ON COLUMN core.config_transfer.created_at IS 'pii:P0';
COMMENT ON COLUMN core.config_transfer.created_by IS 'pii:P1';

CALL sys.enable_tenant_rls('core.config_transfer');
CALL audit.attach_row_audit('core.config_transfer');
GRANT SELECT, INSERT ON core.config_transfer TO yhrm_app_core;
