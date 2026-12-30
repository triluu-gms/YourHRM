-- saas: webhooks (Phase 2; BR-SAAS-058). Tenant systems subscribe to public events (employee.created, ...); the
-- SaaS bus consumer saas.Webhooks turns internal outbox events into thin deliveries (ids and type only, no personal
-- data: D-dev4-05), one per matching subscription, each sent by a job of queue 'webhook' (pointer payload). Bodies
-- are signed with HMAC-SHA256 under the subscription's signing secret (envelope-encrypted with a data key of the
-- tenant's keyring: ADR-0026), retried with exponential back-off over >= 24 h, then parked DEAD (dead-letter list)
-- and replayable.
--
-- 1. saas.webhook_subscription [T]: target URL (https), public event types, optional legal-entity filter, status.
-- 2. saas.webhook_delivery [T]: one event for one subscription, its thin payload and its outcome.
-- 3. saas.webhook_attempt [T]: the delivery log (one row per HTTP attempt: status code, duration, error).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------- subscription
CREATE TABLE saas.webhook_subscription (
  tenant_id            uuid        NOT NULL,
  id                   uuid        NOT NULL DEFAULT sys.uuid_v7(),
  name                 text        NOT NULL,
  url                  text        NOT NULL,
  event_types          text[]      NOT NULL,
  legal_entity_ids     uuid[]      NOT NULL DEFAULT '{}',     -- empty = every legal entity
  secret_enc           bytea       NOT NULL,                  -- envelope: key version, wrapped data key, iv, AES-256-GCM
  secret_last4         text        NOT NULL,
  status               text        NOT NULL DEFAULT 'ACTIVE',
  api_client_id        uuid,                                  -- created through the public API by this client
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int         NOT NULL DEFAULT 0,
  CONSTRAINT webhook_subscription_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT webhook_subscription_client_fk FOREIGN KEY (tenant_id, api_client_id)
    REFERENCES saas.api_client (tenant_id, id),
  CONSTRAINT webhook_subscription_status_ck CHECK (status IN ('ACTIVE','PAUSED','DELETED')),
  CONSTRAINT webhook_subscription_url_ck CHECK (url ~ '^https?://' AND length(url) <= 2000),
  CONSTRAINT webhook_subscription_events_ck CHECK (cardinality(event_types) > 0),
  CONSTRAINT webhook_subscription_name_ck CHECK (length(btrim(name)) BETWEEN 1 AND 120)
);
CREATE INDEX webhook_subscription_tenant_ix ON saas.webhook_subscription (tenant_id, status);
COMMENT ON TABLE saas.webhook_subscription IS '[T] Webhook subscriptions of a tenant (BR-SAAS-058).';
COMMENT ON COLUMN saas.webhook_subscription.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.name IS 'pii:P1';
COMMENT ON COLUMN saas.webhook_subscription.url IS 'pii:P1 endpoint of the tenant''s system';
COMMENT ON COLUMN saas.webhook_subscription.event_types IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.legal_entity_ids IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.secret_enc IS 'pii:P3 signing secret, envelope-encrypted';
COMMENT ON COLUMN saas.webhook_subscription.secret_last4 IS 'pii:P1';
COMMENT ON COLUMN saas.webhook_subscription.status IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.api_client_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.created_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.webhook_subscription.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_subscription.updated_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.webhook_subscription.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.webhook_subscription');
GRANT SELECT, INSERT, UPDATE ON saas.webhook_subscription TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- delivery
CREATE TABLE saas.webhook_delivery (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  subscription_id    uuid        NOT NULL,
  event_id           uuid        NOT NULL,                    -- source outbox event (or a test ping)
  event_type         text        NOT NULL,                    -- public type, e.g. employee.created
  source_event_type  text,                                    -- internal type, e.g. people.EmployeeHired
  payload            jsonb       NOT NULL,                    -- thin: ids, type, time; never personal data
  status             text        NOT NULL DEFAULT 'PENDING',
  attempts           int         NOT NULL DEFAULT 0,
  replays            int         NOT NULL DEFAULT 0,
  job_id             uuid,                                    -- saas.job of the current try (same schema)
  next_attempt_at    timestamptz,
  last_attempt_at    timestamptz,
  last_http_status   int,
  last_error         text,
  delivered_at       timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT webhook_delivery_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT webhook_delivery_event_uq UNIQUE (tenant_id, subscription_id, event_id),
  CONSTRAINT webhook_delivery_subscription_fk FOREIGN KEY (tenant_id, subscription_id)
    REFERENCES saas.webhook_subscription (tenant_id, id),
  CONSTRAINT webhook_delivery_status_ck CHECK (status IN ('PENDING','SUCCEEDED','DEAD','CANCELLED')),
  CONSTRAINT webhook_delivery_type_ck CHECK (event_type ~ '^[a-z]+(\.[a-z_]+)+$')
);
CREATE INDEX webhook_delivery_list_ix ON saas.webhook_delivery (tenant_id, subscription_id, created_at DESC);
CREATE INDEX webhook_delivery_status_ix ON saas.webhook_delivery (tenant_id, status, created_at DESC);
COMMENT ON TABLE saas.webhook_delivery IS '[T] One event for one webhook subscription and its outcome (BR-SAAS-058).';
COMMENT ON COLUMN saas.webhook_delivery.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.subscription_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.event_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.event_type IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.source_event_type IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.payload IS 'pii:P1 record ids only (D-dev4-05)';
COMMENT ON COLUMN saas.webhook_delivery.status IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.attempts IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.replays IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.job_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.next_attempt_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.last_attempt_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.last_http_status IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.last_error IS 'pii:P1 transport error, no response body';
COMMENT ON COLUMN saas.webhook_delivery.delivered_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_delivery.created_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.webhook_delivery');
GRANT SELECT, INSERT, UPDATE ON saas.webhook_delivery TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- attempt log
CREATE TABLE saas.webhook_attempt (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  delivery_id    uuid        NOT NULL,
  attempt_no     int         NOT NULL,
  attempted_at   timestamptz NOT NULL DEFAULT now(),
  http_status    int,
  duration_ms    int,
  error          text,
  CONSTRAINT webhook_attempt_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT webhook_attempt_delivery_fk FOREIGN KEY (tenant_id, delivery_id)
    REFERENCES saas.webhook_delivery (tenant_id, id)
);
CREATE INDEX webhook_attempt_delivery_ix ON saas.webhook_attempt (tenant_id, delivery_id, attempt_no);
COMMENT ON TABLE saas.webhook_attempt IS '[T] Delivery log of the webhooks: one row per HTTP attempt (BR-SAAS-058).';
COMMENT ON COLUMN saas.webhook_attempt.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.delivery_id IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.attempt_no IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.attempted_at IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.http_status IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.duration_ms IS 'pii:P0';
COMMENT ON COLUMN saas.webhook_attempt.error IS 'pii:P1 transport error, no response body';
CALL sys.enable_tenant_rls('saas.webhook_attempt');
GRANT SELECT, INSERT ON saas.webhook_attempt TO yhrm_app_saas;
