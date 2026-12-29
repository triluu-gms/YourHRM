-- saas: API clients become Keycloak confidential clients (BR-SAAS-056; PM decision D-dev4-01 of 2026-12-16,
-- gap-analysis §5 #10, ADR-0005 §5: "no credentials in saas"). saas.api_client keeps the metadata only: the public
-- client id, scopes, legal entities, limits, expiry, status and where the client lives in Keycloak (realm, client
-- uuid and Keycloak clientId of the current secret generation, plus the previous generation during the rotation
-- grace window, D-dev4-02). Rotation with grace creates a new Keycloak client for the new secret and keeps the
-- previous one valid until previous_valid_until, so no Keycloak preview feature is needed. The SHA-256 secret
-- columns remain only for the LOCAL provider (dev / tests, never production) and are NULL for KEYCLOAK clients.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.api_client
  ADD COLUMN credential_provider     text NOT NULL DEFAULT 'LOCAL',
  ADD COLUMN idp_realm               text,
  ADD COLUMN idp_client_uuid         text,
  ADD COLUMN idp_client_id           text,
  ADD COLUMN previous_idp_client_uuid text,
  ADD COLUMN previous_idp_client_id  text,
  ALTER COLUMN secret_bidx DROP NOT NULL,
  ALTER COLUMN secret_last4 DROP NOT NULL;

ALTER TABLE saas.api_client DROP CONSTRAINT api_client_bidx_ck;
ALTER TABLE saas.api_client DROP CONSTRAINT api_client_previous_ck;
ALTER TABLE saas.api_client
  ADD CONSTRAINT api_client_provider_ck CHECK (credential_provider IN ('LOCAL','KEYCLOAK')),
  ADD CONSTRAINT api_client_bidx_ck CHECK (secret_bidx IS NULL OR secret_bidx ~ '^[a-f0-9]{64}$'),
  ADD CONSTRAINT api_client_local_ck CHECK ((credential_provider = 'LOCAL') = (secret_bidx IS NOT NULL)),
  ADD CONSTRAINT api_client_keycloak_ck CHECK (credential_provider = 'LOCAL'
                                              OR (idp_client_uuid IS NOT NULL AND idp_client_id IS NOT NULL)),
  ADD CONSTRAINT api_client_previous_ck CHECK (
      (previous_valid_until IS NULL) = (previous_secret_bidx IS NULL AND previous_idp_client_id IS NULL));
CREATE UNIQUE INDEX api_client_idp_client_uq ON saas.api_client (idp_client_id) WHERE idp_client_id IS NOT NULL;
CREATE UNIQUE INDEX api_client_previous_idp_client_uq ON saas.api_client (previous_idp_client_id)
  WHERE previous_idp_client_id IS NOT NULL;

COMMENT ON TABLE saas.api_client IS
  '[T] API keys and OAuth client-credentials clients of a tenant (BR-SAAS-056); credentials held in Keycloak (D-dev4-01).';
COMMENT ON COLUMN saas.api_client.credential_provider IS 'pii:P0 KEYCLOAK (production) or LOCAL (dev / tests only)';
COMMENT ON COLUMN saas.api_client.idp_realm IS 'pii:P0 Keycloak realm of the client; null = shared realm';
COMMENT ON COLUMN saas.api_client.idp_client_uuid IS 'pii:P0 Keycloak internal id of the current secret generation';
COMMENT ON COLUMN saas.api_client.idp_client_id IS 'pii:P0 Keycloak clientId of the current secret generation';
COMMENT ON COLUMN saas.api_client.previous_idp_client_uuid IS 'pii:P0 previous generation during the grace window';
COMMENT ON COLUMN saas.api_client.previous_idp_client_id IS 'pii:P0 previous generation during the grace window';
COMMENT ON COLUMN saas.api_client.secret_bidx IS 'pii:P3 LOCAL provider only: sha-256 of the secret; null for KEYCLOAK';
COMMENT ON COLUMN saas.api_client.secret_last4 IS 'pii:P1 LOCAL provider only';

-- Where a presented public client id lives (the token endpoint and API keys run before the tenant is known).
CREATE OR REPLACE FUNCTION saas.api_client_idp(p_client_id text)
RETURNS TABLE (tenant_id uuid, id uuid, kind text, status text, expires_at timestamptz, credential_provider text,
               idp_realm text, idp_client_id text, previous_idp_client_id text, previous_valid_until timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT c.tenant_id, c.id, c.kind, c.status, c.expires_at, c.credential_provider, c.idp_realm, c.idp_client_id,
         c.previous_idp_client_id, c.previous_valid_until
    FROM saas.api_client c
   WHERE c.client_id = p_client_id;
$$;

-- Which API client a Keycloak access token belongs to (its azp = the Keycloak clientId of a secret generation).
CREATE OR REPLACE FUNCTION saas.api_client_by_idp_client(p_idp_client_id text)
RETURNS TABLE (tenant_id uuid, id uuid, client_id text, current_generation boolean, previous_valid_until timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT c.tenant_id, c.id, c.client_id, c.idp_client_id = p_idp_client_id, c.previous_valid_until
    FROM saas.api_client c
   WHERE c.credential_provider = 'KEYCLOAK'
     AND (c.idp_client_id = p_idp_client_id OR c.previous_idp_client_id = p_idp_client_id);
$$;

REVOKE EXECUTE ON FUNCTION saas.api_client_idp(text), saas.api_client_by_idp_client(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.api_client_idp(text), saas.api_client_by_idp_client(text) TO yhrm_app_saas;
