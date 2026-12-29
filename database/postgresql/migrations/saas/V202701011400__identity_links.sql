-- saas: one person, accounts in several tenants (BR-SAAS-044). Accounts stay separate per tenant (usernames are
-- tenant-scoped, ESS activation never reuses another tenant's identity); they are joined ONLY when the person links
-- them on purpose:
--   1. signed in to the account to be linked (tenant B), the person asks for a one-time link code (15 min, stored as a
--      SHA-256 hash only);
--   2. signed in to their other account (tenant A, identity I) with a fresh MFA sign-in, they enter the code: the
--      account in B is re-pointed to identity I (Core user_account.identity_id), I joins B's Organization, B's former
--      identity is disabled (kept, so an unlink restores it);
--   3. either tenant's account can be unlinked by the person later.
-- saas.identity_link is a PLATFORM table spanning two tenants, so tenant code never reads it directly: the SECURITY
-- DEFINER functions below check the bound tenant (app.tenant_id) and the person's identity on each call.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.identity_link (
  id                      uuid        NOT NULL DEFAULT sys.uuid_v7(),
  target_tenant_id        uuid        NOT NULL,                  -- tenant of the account being linked (B)
  target_user_account_id  uuid        NOT NULL,                  -- core.user_account (soft ref)
  previous_identity_id    uuid        NOT NULL,                  -- B's own identity before the link
  code_hash               text,
  status                  text        NOT NULL DEFAULT 'OFFERED',
  offered_at              timestamptz NOT NULL DEFAULT now(),
  expires_at              timestamptz NOT NULL,
  identity_id             uuid,                                  -- the identity used for both accounts (I)
  home_tenant_id          uuid,                                  -- the tenant the code was redeemed from (A)
  linked_at               timestamptz,
  unlinked_at             timestamptz,
  end_reason              text,
  CONSTRAINT identity_link_pk PRIMARY KEY (id),
  CONSTRAINT identity_link_status_ck CHECK (status IN ('OFFERED','LINKED','UNLINKED','EXPIRED','REPLACED')),
  CONSTRAINT identity_link_linked_ck
    CHECK (status NOT IN ('LINKED','UNLINKED') OR (identity_id IS NOT NULL AND home_tenant_id IS NOT NULL
                                                    AND linked_at IS NOT NULL)),
  CONSTRAINT identity_link_other_tenant_ck CHECK (home_tenant_id IS NULL OR home_tenant_id <> target_tenant_id),
  CONSTRAINT identity_link_other_identity_ck CHECK (identity_id IS NULL OR identity_id <> previous_identity_id),
  CONSTRAINT identity_link_window_ck CHECK (expires_at <= offered_at + interval '15 minutes'),
  CONSTRAINT identity_link_end_ck CHECK (end_reason IS NULL OR end_reason IN ('UNLINKED_BY_USER','LINK_FAILED'))
);
CREATE UNIQUE INDEX identity_link_code_uq ON saas.identity_link (code_hash) WHERE status = 'OFFERED';
CREATE UNIQUE INDEX identity_link_account_uq ON saas.identity_link (target_tenant_id, target_user_account_id)
  WHERE status = 'LINKED';
CREATE INDEX identity_link_identity_ix ON saas.identity_link (identity_id) WHERE status = 'LINKED';
COMMENT ON TABLE saas.identity_link IS
  '[P] A person''s deliberate link of their account in one tenant to their identity in another (BR-SAAS-044).';
COMMENT ON COLUMN saas.identity_link.id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.target_tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.target_user_account_id IS 'pii:P1 tenant user account';
COMMENT ON COLUMN saas.identity_link.previous_identity_id IS 'pii:P1 Keycloak user id';
COMMENT ON COLUMN saas.identity_link.code_hash IS 'pii:P0 SHA-256 of the one-time link code (never the code)';
COMMENT ON COLUMN saas.identity_link.status IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.offered_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.identity_id IS 'pii:P1 Keycloak user id used for both accounts';
COMMENT ON COLUMN saas.identity_link.home_tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.linked_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.unlinked_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_link.end_reason IS 'pii:P0';

-- the bound tenant, or an error (tenant code only)
CREATE OR REPLACE FUNCTION saas.identity_link_tenant()
RETURNS uuid LANGUAGE plpgsql STABLE SET search_path = saas, pg_temp
AS $$
DECLARE
  v uuid := nullif(current_setting('app.tenant_id', true), '')::uuid;
BEGIN
  IF v IS NULL THEN
    RAISE EXCEPTION 'a tenant context is required' USING ERRCODE = '42501';
  END IF;
  RETURN v;
END $$;

-- step 1: in tenant B, the signed-in account asks for a code (an older open offer of the account is replaced)
CREATE OR REPLACE FUNCTION saas.identity_link_offer(p_user uuid, p_identity uuid, p_code_hash text, p_minutes int)
RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
DECLARE
  v_tenant uuid := saas.identity_link_tenant();
  v_id uuid;
BEGIN
  IF p_minutes NOT BETWEEN 1 AND 15 THEN
    RAISE EXCEPTION 'a link code lasts 1 to 15 minutes' USING ERRCODE = '22023';
  END IF;
  UPDATE saas.identity_link SET status = 'REPLACED', code_hash = NULL
   WHERE target_tenant_id = v_tenant AND target_user_account_id = p_user AND status = 'OFFERED';
  INSERT INTO saas.identity_link (target_tenant_id, target_user_account_id, previous_identity_id, code_hash,
                                  offered_at, expires_at)
  VALUES (v_tenant, p_user, p_identity, p_code_hash, now(), now() + make_interval(mins => p_minutes))
  RETURNING id INTO v_id;
  RETURN v_id;
END $$;

-- step 2: in tenant A, identity p_identity redeems the code; LINKED at once (the caller compensates with
-- identity_link_end(..., 'LINK_FAILED') when Keycloak or Core refuses)
CREATE OR REPLACE FUNCTION saas.identity_link_redeem(p_code_hash text, p_identity uuid)
RETURNS TABLE (id uuid, target_tenant_id uuid, target_user_account_id uuid, previous_identity_id uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
DECLARE
  v_tenant uuid := saas.identity_link_tenant();
  v saas.identity_link%ROWTYPE;
BEGIN
  SELECT * INTO v FROM saas.identity_link l
   WHERE l.code_hash = p_code_hash AND l.status = 'OFFERED' FOR UPDATE;
  IF NOT FOUND OR v.expires_at < now() THEN
    RAISE EXCEPTION 'invalid or expired link code' USING ERRCODE = 'P0002';
  END IF;
  IF v.target_tenant_id = v_tenant OR v.previous_identity_id = p_identity THEN
    RAISE EXCEPTION 'the code belongs to this account' USING ERRCODE = '22023';
  END IF;
  IF EXISTS (SELECT 1 FROM saas.identity_link x WHERE x.status = 'LINKED' AND x.identity_id = p_identity
                AND x.target_tenant_id = v.target_tenant_id) THEN
    RAISE EXCEPTION 'already linked to an account of that tenant' USING ERRCODE = '23505';
  END IF;
  UPDATE saas.identity_link l SET status = 'LINKED', code_hash = NULL, identity_id = p_identity,
         home_tenant_id = v_tenant, linked_at = now()
   WHERE l.id = v.id;
  RETURN QUERY SELECT v.id, v.target_tenant_id, v.target_user_account_id, v.previous_identity_id;
END $$;

-- the person's links (both directions) with the tenants' names, for the tenant switcher
CREATE OR REPLACE FUNCTION saas.identity_links_of(p_identity uuid)
RETURNS TABLE (id uuid, home_tenant_id uuid, home_slug text, home_name text, target_tenant_id uuid,
               target_slug text, target_name text, target_user_account_id uuid, linked_at timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT l.id, l.home_tenant_id, h.slug, h.name, l.target_tenant_id, t.slug, t.name, l.target_user_account_id,
         l.linked_at
    FROM saas.identity_link l
    JOIN saas.tenant h ON h.id = l.home_tenant_id
    JOIN saas.tenant t ON t.id = l.target_tenant_id
   WHERE l.status = 'LINKED' AND l.identity_id = p_identity
     AND saas.identity_link_tenant() IS NOT NULL
   ORDER BY l.linked_at;
$$;

-- step 3 / compensation: ends a link of p_identity
CREATE OR REPLACE FUNCTION saas.identity_link_end(p_id uuid, p_identity uuid, p_reason text)
RETURNS TABLE (target_tenant_id uuid, target_user_account_id uuid, previous_identity_id uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
DECLARE
  v saas.identity_link%ROWTYPE;
BEGIN
  PERFORM saas.identity_link_tenant();
  UPDATE saas.identity_link l SET status = 'UNLINKED', unlinked_at = now(), end_reason = p_reason
   WHERE l.id = p_id AND l.identity_id = p_identity AND l.status = 'LINKED'
  RETURNING l.* INTO v;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'no such link' USING ERRCODE = 'P0002';
  END IF;
  RETURN QUERY SELECT v.target_tenant_id, v.target_user_account_id, v.previous_identity_id;
END $$;

REVOKE ALL ON saas.identity_link FROM PUBLIC;
GRANT SELECT ON saas.identity_link TO yhrm_platform;
REVOKE EXECUTE ON FUNCTION saas.identity_link_offer(uuid, uuid, text, int), saas.identity_link_redeem(text, uuid),
  saas.identity_links_of(uuid), saas.identity_link_end(uuid, uuid, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.identity_link_offer(uuid, uuid, text, int), saas.identity_link_redeem(text, uuid),
  saas.identity_links_of(uuid), saas.identity_link_end(uuid, uuid, text) TO yhrm_app_saas;
