-- saas: API clients and the public REST API (Phase 2; BR-SAAS-055, 056, 057).
--
-- 1. saas.api_client [T]: an API key or an OAuth 2.0 client-credentials client of a tenant, created by the Tenant
--    Admin. Holds the public client id, the SHA-256 of the secret (256-bit random, shown once; never stored in clear),
--    the previous secret's hash during the rotation grace window, the scopes (<resource>:read, personal_data:read,
--    pay_data:read, webhooks:write), an optional legal-entity restriction, per-client rate limits, expiry and
--    revocation. Decision D-dev4-01: YourHRM verifies the secret itself (Keycloak confidential clients later).
-- 2. saas.api_access_token [T]: opaque access tokens of the client-credentials grant (hash only, short-lived).
-- 3. saas.api_usage [T]: requests / errors / throttled per client and day (usage per client, daily quota).
-- 4. saas.api_idempotency [T]: responses of POST requests by Idempotency-Key (replayed within the window).
-- Authentication runs before the tenant is known, so the lookups by client id / token hash are SECURITY DEFINER
-- functions that return only what is needed to verify a credential; everything else is read under RLS afterwards.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------- api_client
CREATE TABLE saas.api_client (
  tenant_id              uuid        NOT NULL,
  id                     uuid        NOT NULL DEFAULT sys.uuid_v7(),
  name                   text        NOT NULL,
  description            text,
  kind                   text        NOT NULL,                  -- API_KEY | OAUTH_CLIENT
  client_id              text        NOT NULL,                  -- public identifier, unique platform-wide
  secret_bidx            text        NOT NULL,                  -- sha-256 (hex) of the current secret
  secret_last4           text        NOT NULL,
  previous_secret_bidx   text,                                  -- previous secret during the rotation grace window
  previous_valid_until   timestamptz,
  scopes                 text[]      NOT NULL,
  legal_entity_ids       uuid[]      NOT NULL DEFAULT '{}',     -- empty = every legal entity of the tenant
  rate_limit_per_minute  int,                                   -- null = tenant / plan default
  daily_quota            int,                                   -- null = tenant / plan default
  status                 text        NOT NULL DEFAULT 'ACTIVE',
  expires_at             timestamptz,
  rotated_at             timestamptz,
  revoked_at             timestamptz,
  revoked_by             uuid,
  revoke_reason          text,
  created_at             timestamptz NOT NULL DEFAULT now(),
  created_by             uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  updated_by             uuid,
  version                int         NOT NULL DEFAULT 0,
  CONSTRAINT api_client_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT api_client_client_id_uq UNIQUE (client_id),
  CONSTRAINT api_client_kind_ck CHECK (kind IN ('API_KEY','OAUTH_CLIENT')),
  CONSTRAINT api_client_status_ck CHECK (status IN ('ACTIVE','REVOKED')),
  CONSTRAINT api_client_client_id_ck CHECK (client_id ~ '^yh[kc]_[a-f0-9]{24}$'),
  CONSTRAINT api_client_bidx_ck CHECK (secret_bidx ~ '^[a-f0-9]{64}$'),
  CONSTRAINT api_client_scopes_ck CHECK (cardinality(scopes) > 0),
  CONSTRAINT api_client_name_ck CHECK (length(btrim(name)) BETWEEN 1 AND 120),
  CONSTRAINT api_client_limits_ck CHECK ((rate_limit_per_minute IS NULL OR rate_limit_per_minute > 0)
                                         AND (daily_quota IS NULL OR daily_quota > 0)),
  CONSTRAINT api_client_revoked_ck CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL)),
  CONSTRAINT api_client_previous_ck CHECK ((previous_secret_bidx IS NULL) = (previous_valid_until IS NULL))
);
CREATE INDEX api_client_tenant_ix ON saas.api_client (tenant_id, status, created_at);
COMMENT ON TABLE saas.api_client IS
  '[T] API keys and OAuth client-credentials clients of a tenant (BR-SAAS-056). Secret hashes only.';
COMMENT ON COLUMN saas.api_client.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.id IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.name IS 'pii:P1 integration name';
COMMENT ON COLUMN saas.api_client.description IS 'pii:P1';
COMMENT ON COLUMN saas.api_client.kind IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.client_id IS 'pii:P1 public client identifier';
COMMENT ON COLUMN saas.api_client.secret_bidx IS 'pii:P1 sha-256 of the secret (credential verifier, never the secret)';
COMMENT ON COLUMN saas.api_client.secret_last4 IS 'pii:P1 last 4 characters of the secret, for recognition';
COMMENT ON COLUMN saas.api_client.previous_secret_bidx IS 'pii:P1 sha-256 of the rotated-out secret';
COMMENT ON COLUMN saas.api_client.previous_valid_until IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.scopes IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.legal_entity_ids IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.rate_limit_per_minute IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.daily_quota IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.status IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.rotated_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.revoked_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.revoked_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.api_client.revoke_reason IS 'pii:P1';
COMMENT ON COLUMN saas.api_client.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.created_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.api_client.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_client.updated_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.api_client.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.api_client');
GRANT SELECT, INSERT, UPDATE ON saas.api_client TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- api_access_token
CREATE TABLE saas.api_access_token (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  api_client_id  uuid        NOT NULL,                        -- saas.api_client (same schema, same tenant)
  token_bidx     text        NOT NULL,                        -- sha-256 (hex) of the opaque token
  expires_at     timestamptz NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT api_access_token_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT api_access_token_bidx_uq UNIQUE (token_bidx),
  CONSTRAINT api_access_token_client_fk FOREIGN KEY (tenant_id, api_client_id)
    REFERENCES saas.api_client (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT api_access_token_bidx_ck CHECK (token_bidx ~ '^[a-f0-9]{64}$')
);
CREATE INDEX api_access_token_client_ix ON saas.api_access_token (tenant_id, api_client_id, expires_at);
COMMENT ON TABLE saas.api_access_token IS
  '[T] Opaque access tokens of the OAuth client-credentials grant (BR-SAAS-056). Hash only, short-lived.';
COMMENT ON COLUMN saas.api_access_token.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_access_token.id IS 'pii:P0';
COMMENT ON COLUMN saas.api_access_token.api_client_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_access_token.token_bidx IS 'pii:P1 sha-256 of the token (never the token)';
COMMENT ON COLUMN saas.api_access_token.expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_access_token.created_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.api_access_token');
GRANT SELECT, INSERT, DELETE ON saas.api_access_token TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- api_usage
CREATE TABLE saas.api_usage (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  api_client_id  uuid        NOT NULL,
  usage_date     date        NOT NULL,                        -- Asia/Ho_Chi_Minh business date
  requests       bigint      NOT NULL DEFAULT 0,
  errors         bigint      NOT NULL DEFAULT 0,               -- 4xx / 5xx answered (429 excluded)
  throttled      bigint      NOT NULL DEFAULT 0,               -- 429 answered
  last_used_at   timestamptz,
  CONSTRAINT api_usage_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT api_usage_day_uq UNIQUE (tenant_id, api_client_id, usage_date),
  CONSTRAINT api_usage_client_fk FOREIGN KEY (tenant_id, api_client_id)
    REFERENCES saas.api_client (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT api_usage_counts_ck CHECK (requests >= 0 AND errors >= 0 AND throttled >= 0)
);
COMMENT ON TABLE saas.api_usage IS '[T] Public API usage per client and day (BR-SAAS-056 usage, BR-SAAS-057 daily quota).';
COMMENT ON COLUMN saas.api_usage.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.id IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.api_client_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.usage_date IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.requests IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.errors IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.throttled IS 'pii:P0';
COMMENT ON COLUMN saas.api_usage.last_used_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.api_usage');
GRANT SELECT, INSERT, UPDATE ON saas.api_usage TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- api_idempotency
CREATE TABLE saas.api_idempotency (
  tenant_id       uuid        NOT NULL,
  id              uuid        NOT NULL DEFAULT sys.uuid_v7(),
  api_client_id   uuid        NOT NULL,
  idem_key        text        NOT NULL,
  request_sha256  text        NOT NULL,                       -- method + path + body
  response_status int         NOT NULL,
  response_body   text,                                       -- the public API never answers P3 data
  created_at      timestamptz NOT NULL DEFAULT now(),
  expires_at      timestamptz NOT NULL,
  CONSTRAINT api_idempotency_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT api_idempotency_key_uq UNIQUE (tenant_id, api_client_id, idem_key),
  CONSTRAINT api_idempotency_client_fk FOREIGN KEY (tenant_id, api_client_id)
    REFERENCES saas.api_client (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT api_idempotency_key_ck CHECK (idem_key ~ '^[A-Za-z0-9._:-]{8,128}$')
);
CREATE INDEX api_idempotency_expiry_ix ON saas.api_idempotency (tenant_id, expires_at);
COMMENT ON TABLE saas.api_idempotency IS
  '[T] Responses of public API POST requests by Idempotency-Key (BR-SAAS-055), kept for the replay window.';
COMMENT ON COLUMN saas.api_idempotency.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.id IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.api_client_id IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.idem_key IS 'pii:P0 client-chosen key';
COMMENT ON COLUMN saas.api_idempotency.request_sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.response_status IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.response_body IS 'pii:P1 response of a write endpoint (configuration ids, no personal data)';
COMMENT ON COLUMN saas.api_idempotency.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.api_idempotency.expires_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.api_idempotency');
GRANT SELECT, INSERT, DELETE ON saas.api_idempotency TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- credential lookups
-- Only what verifying a credential needs; the caller then binds the returned tenant and reads under RLS.
CREATE OR REPLACE FUNCTION saas.api_client_credential(p_client_id text)
RETURNS TABLE (tenant_id uuid, id uuid, kind text, secret_bidx text, previous_secret_bidx text,
               previous_valid_until timestamptz, status text, expires_at timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT c.tenant_id, c.id, c.kind, c.secret_bidx, c.previous_secret_bidx, c.previous_valid_until, c.status,
         c.expires_at
    FROM saas.api_client c
   WHERE c.client_id = p_client_id;
$$;

CREATE OR REPLACE FUNCTION saas.api_token_owner(p_token_bidx text)
RETURNS TABLE (tenant_id uuid, api_client_id uuid, expires_at timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT t.tenant_id, t.api_client_id, t.expires_at
    FROM saas.api_access_token t
   WHERE t.token_bidx = p_token_bidx;
$$;

REVOKE EXECUTE ON FUNCTION saas.api_client_credential(text), saas.api_token_owner(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.api_client_credential(text), saas.api_token_owner(text) TO yhrm_app_saas;
