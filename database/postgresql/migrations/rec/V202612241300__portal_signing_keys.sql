-- Recruitment Phase 2 round 2 (Dev4, D-rec-dev4-02): the candidate portal signing key comes from the keyring, is
-- rotated, and links die when their application closes.
--
-- rec.portal_signing_key (C25 stand-in, NFR-REC-011, ADR-0026): the HMAC-SHA256 keys that sign the candidate portal
--   magic links and sessions, one ACTIVE version per tenant. The key is a data key of the SaaS key service
--   (shared.common.crypto.DataKeys, the same envelope pattern as Core's EnvelopeCipher): only its form WRAPPED by the
--   tenant KEK is stored here, the plaintext lives in memory only. Rotation retires the ACTIVE version with a grace
--   period (verify_until) during which links and sessions signed with it are still accepted; an emergency rotation
--   ends the grace at once. No row audit (the wrapped key would land in the never-purged audit store); the rotation
--   is a business action in audit.audit_event (ROTATE_PORTAL_KEY) without key material.
--
-- rec.tg_application_closed_revoke_portal (D-rec-dev4-02 (3)): when an application reaches a terminal status
--   (HIRED / REJECTED / WITHDRAWN / CLOSED) every live portal link of that application is revoked in the same
--   transaction, whichever service closed it. PRIVACY links (candidate-level, DSR) are kept.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE rec.portal_signing_key (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  key_version       int NOT NULL,
  wrapped_key       bytea NOT NULL,
  wrap_key_version  int NOT NULL,
  status            text NOT NULL DEFAULT 'ACTIVE',
  activated_at      timestamptz NOT NULL DEFAULT now(),
  retired_at        timestamptz,
  verify_until      timestamptz,
  rotation_reason   text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT portal_signing_key_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT portal_signing_key_version_uq UNIQUE (tenant_id, key_version),
  CONSTRAINT portal_signing_key_version_ck CHECK (key_version >= 1),
  CONSTRAINT portal_signing_key_status_ck CHECK (status IN ('ACTIVE','RETIRED')),
  CONSTRAINT portal_signing_key_retired_ck CHECK ((status = 'ACTIVE') = (retired_at IS NULL)
                                                  AND (status = 'ACTIVE' OR verify_until IS NOT NULL)),
  CONSTRAINT portal_signing_key_reason_ck CHECK (rotation_reason IS NULL OR length(rotation_reason) <= 200)
);
CREATE UNIQUE INDEX portal_signing_key_one_active_ix ON rec.portal_signing_key (tenant_id) WHERE status = 'ACTIVE';
COMMENT ON TABLE rec.portal_signing_key IS
  'HMAC keys of the candidate portal links / sessions (D-rec-dev4-02, ADR-0026): data keys of the SaaS key service, '
  'stored only wrapped by the tenant KEK. One ACTIVE version per tenant; a RETIRED version verifies until verify_until.';
COMMENT ON COLUMN rec.portal_signing_key.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.id IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.key_version IS 'pii:P0 carried in every token';
COMMENT ON COLUMN rec.portal_signing_key.wrapped_key IS 'pii:P0 secret material, wrapped by the tenant KEK (never logged)';
COMMENT ON COLUMN rec.portal_signing_key.wrap_key_version IS 'pii:P0 version of the tenant KEK that wrapped it';
COMMENT ON COLUMN rec.portal_signing_key.status IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.activated_at IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.retired_at IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.verify_until IS 'pii:P0 end of the grace period of a RETIRED key';
COMMENT ON COLUMN rec.portal_signing_key.rotation_reason IS 'pii:P0 SCHEDULED / MANUAL / COMPROMISED';
COMMENT ON COLUMN rec.portal_signing_key.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.portal_signing_key.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.portal_signing_key.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.portal_signing_key.version IS 'pii:P0';

CALL sys.enable_tenant_rls('rec.portal_signing_key'::regclass);
CALL sys.attach_touch_trigger('rec.portal_signing_key'::regclass);
GRANT SELECT, INSERT, UPDATE ON rec.portal_signing_key TO yhrm_app_rec;

CREATE OR REPLACE FUNCTION rec.tg_application_closed_revoke_portal()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = rec, pg_temp
AS $$
BEGIN
  UPDATE rec.candidate_portal_token
     SET revoked_at = now()
   WHERE tenant_id = NEW.tenant_id
     AND application_id = NEW.id
     AND purpose <> 'PRIVACY'
     AND revoked_at IS NULL;
  RETURN NULL;
END $$;
COMMENT ON FUNCTION rec.tg_application_closed_revoke_portal() IS
  'Revokes the portal links of an application that reached HIRED / REJECTED / WITHDRAWN / CLOSED (D-rec-dev4-02).';

CREATE TRIGGER application_closed_revoke_portal
  AFTER UPDATE OF status ON rec.application
  FOR EACH ROW
  WHEN (NEW.status IN ('HIRED','REJECTED','WITHDRAWN','CLOSED') AND OLD.status IS DISTINCT FROM NEW.status)
  EXECUTE FUNCTION rec.tg_application_closed_revoke_portal();
