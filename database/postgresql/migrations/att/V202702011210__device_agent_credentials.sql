-- att (P2C Dev3, BR-ATT-021, NFR-ATT-004 / 010): credentials of the on-premise connector agent. An administrator issues
-- a credential for ONE online device; the agent sends it in the X-Device-Credential header to the agent API
-- (/api/v1/attendance/agent/v1/*) instead of signing in as a technical user. The token names its tenant and its
-- credential id; only the SHA-256 of its secret is stored, the token itself is shown once. A credential writes punches
-- only for its own device, inside its own tenant (RLS): NFR-ATT-010.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.device_agent_credential (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  device_id        uuid NOT NULL,
  label            text NOT NULL,
  secret_sha256    bytea NOT NULL,
  secret_hint      text NOT NULL,                       -- last 4 characters of the token, to recognise it
  expires_at       timestamptz,
  revoked_at       timestamptz,
  revoked_by       uuid,
  revoke_reason    text,
  last_used_at     timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT device_agent_credential_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT device_agent_credential_device_fk FOREIGN KEY (tenant_id, device_id) REFERENCES att.device (tenant_id, id),
  CONSTRAINT device_agent_credential_label_ck CHECK (length(label) BETWEEN 1 AND 100),
  CONSTRAINT device_agent_credential_secret_ck CHECK (length(secret_sha256) = 32),
  CONSTRAINT device_agent_credential_hint_ck CHECK (length(secret_hint) = 4),
  CONSTRAINT device_agent_credential_revoked_ck CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL)),
  CONSTRAINT device_agent_credential_reason_ck CHECK (revoke_reason IS NULL OR length(revoke_reason) <= 500)
);
CREATE INDEX device_agent_credential_device_ix ON att.device_agent_credential (tenant_id, device_id);
COMMENT ON TABLE att.device_agent_credential IS
  'Credentials of the on-premise connector agent, one device each (BR-ATT-021, NFR-ATT-010); only the secret hash is kept';
COMMENT ON COLUMN att.device_agent_credential.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.device_agent_credential.id IS 'pii:P0 UUIDv7, part of the token';
COMMENT ON COLUMN att.device_agent_credential.device_id IS 'pii:P0 the only device the credential pushes for';
COMMENT ON COLUMN att.device_agent_credential.label IS 'pii:P0 administrator label (site / agent host)';
COMMENT ON COLUMN att.device_agent_credential.secret_sha256 IS 'pii:P0 SHA-256 of the token secret (the token is never stored)';
COMMENT ON COLUMN att.device_agent_credential.secret_hint IS 'pii:P0 last 4 characters of the token';
COMMENT ON COLUMN att.device_agent_credential.expires_at IS 'pii:P0 optional expiry';
COMMENT ON COLUMN att.device_agent_credential.revoked_at IS 'pii:P0 when the credential was revoked';
COMMENT ON COLUMN att.device_agent_credential.revoked_by IS 'pii:P1 user who revoked it';
COMMENT ON COLUMN att.device_agent_credential.revoke_reason IS 'pii:P1 why it was revoked';
COMMENT ON COLUMN att.device_agent_credential.last_used_at IS 'pii:P0 last authenticated call (updated at most once a minute)';
COMMENT ON COLUMN att.device_agent_credential.created_at IS 'pii:P0 issued';
COMMENT ON COLUMN att.device_agent_credential.created_by IS 'pii:P1 user who issued it';

CALL sys.enable_tenant_rls('att.device_agent_credential'::regclass);
-- not row-audited (last_used_at moves on every minute of traffic): issue and revoke are business-audited by the service
GRANT SELECT, INSERT ON att.device_agent_credential TO yhrm_app_att;
GRANT UPDATE (revoked_at, revoked_by, revoke_reason, last_used_at) ON att.device_agent_credential TO yhrm_app_att;
