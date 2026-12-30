-- saas: the integration hub (Phase 2; BR-SAAS-068, ADR-0016). Every live integration goes through one hub: a
-- connection per tenant and connector (accounting, bank host-to-host, VSS I-VAN, e-signature ...), its non-secret
-- configuration, its credentials envelope-encrypted with a data key of the tenant's keyring (ADR-0026), and an
-- execution log whose request / response summaries are masked (no personal data), with retry and an alert to the
-- Tenant Admin on failure. Connectors are code (Spring beans); Phase 2 ships certified-connector stubs only.
--
-- 1. saas.integration_connection [T]
-- 2. saas.integration_run [T]
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------- connection
CREATE TABLE saas.integration_connection (
  tenant_id              uuid        NOT NULL,
  id                     uuid        NOT NULL DEFAULT sys.uuid_v7(),
  connector_code         text        NOT NULL,
  name                   text        NOT NULL,
  legal_entity_id        uuid,                                   -- core.legal_entity (soft); null = tenant-wide
  config                 jsonb       NOT NULL DEFAULT '{}'::jsonb, -- non-secret settings only
  credentials_enc        bytea,                                  -- envelope: JSON object of the secret fields
  credential_fields      text[]      NOT NULL DEFAULT '{}',      -- names of the fields set (never values)
  credentials_set_at     timestamptz,
  status                 text        NOT NULL DEFAULT 'ACTIVE',
  alert_on_failure       boolean     NOT NULL DEFAULT true,
  last_run_at            timestamptz,
  last_run_status        text,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int         NOT NULL DEFAULT 0,
  CONSTRAINT integration_connection_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT integration_connection_code_ck CHECK (connector_code ~ '^[a-z][a-z0-9-]{1,40}$'),
  CONSTRAINT integration_connection_status_ck CHECK (status IN ('ACTIVE','DISABLED','DELETED')),
  CONSTRAINT integration_connection_name_ck CHECK (length(btrim(name)) BETWEEN 1 AND 120),
  CONSTRAINT integration_connection_run_status_ck CHECK (last_run_status IS NULL
                                                         OR last_run_status IN ('SUCCEEDED','FAILED'))
);
CREATE INDEX integration_connection_tenant_ix ON saas.integration_connection (tenant_id, status, connector_code);
COMMENT ON TABLE saas.integration_connection IS '[T] Connections of the integration hub (BR-SAAS-068).';
COMMENT ON COLUMN saas.integration_connection.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.connector_code IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.name IS 'pii:P1';
COMMENT ON COLUMN saas.integration_connection.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.config IS 'pii:P1 non-secret connector settings';
COMMENT ON COLUMN saas.integration_connection.credentials_enc IS 'pii:P3 provider credentials, envelope-encrypted';
COMMENT ON COLUMN saas.integration_connection.credential_fields IS 'pii:P0 names of the credential fields set';
COMMENT ON COLUMN saas.integration_connection.credentials_set_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.status IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.alert_on_failure IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.last_run_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.last_run_status IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.created_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.integration_connection.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_connection.updated_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.integration_connection.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.integration_connection');
GRANT SELECT, INSERT, UPDATE ON saas.integration_connection TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- run log
CREATE TABLE saas.integration_run (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  connection_id      uuid        NOT NULL,
  operation          text        NOT NULL,
  status             text        NOT NULL DEFAULT 'RUNNING',
  attempt            int         NOT NULL DEFAULT 1,
  retry_of           uuid,                                     -- the failed run this one retries (same schema)
  trigger            text        NOT NULL DEFAULT 'MANUAL',
  request_summary    jsonb,                                    -- masked
  response_summary   jsonb,                                    -- masked
  external_ref       text,
  error              text,
  started_at         timestamptz NOT NULL DEFAULT now(),
  finished_at        timestamptz,
  started_by         uuid,
  CONSTRAINT integration_run_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT integration_run_connection_fk FOREIGN KEY (tenant_id, connection_id)
    REFERENCES saas.integration_connection (tenant_id, id),
  CONSTRAINT integration_run_status_ck CHECK (status IN ('RUNNING','SUCCEEDED','FAILED')),
  CONSTRAINT integration_run_trigger_ck CHECK (trigger IN ('MANUAL','TEST','RETRY','MODULE','SCHEDULE')),
  CONSTRAINT integration_run_operation_ck CHECK (operation ~ '^[a-z][a-z0-9_]{1,60}$')
);
CREATE INDEX integration_run_connection_ix ON saas.integration_run (tenant_id, connection_id, started_at DESC);
COMMENT ON TABLE saas.integration_run IS '[T] Execution log of the integration hub, payloads masked (BR-SAAS-068).';
COMMENT ON COLUMN saas.integration_run.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.connection_id IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.operation IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.status IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.attempt IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.retry_of IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.trigger IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.request_summary IS 'pii:P1 masked summary (personal data replaced)';
COMMENT ON COLUMN saas.integration_run.response_summary IS 'pii:P1 masked summary (personal data replaced)';
COMMENT ON COLUMN saas.integration_run.external_ref IS 'pii:P1 reference of the remote system';
COMMENT ON COLUMN saas.integration_run.error IS 'pii:P1';
COMMENT ON COLUMN saas.integration_run.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.finished_at IS 'pii:P0';
COMMENT ON COLUMN saas.integration_run.started_by IS 'pii:P1 user account id';
CALL sys.enable_tenant_rls('saas.integration_run');
GRANT SELECT, INSERT, UPDATE ON saas.integration_run TO yhrm_app_saas;
