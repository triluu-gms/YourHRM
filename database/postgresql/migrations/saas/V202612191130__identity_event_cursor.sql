-- Identity security events into the tenant audit store (BR-CORE-091, BR-SAAS-085, US-SAAS-029):
--   * identity_event_cursor [T]: how far the identity provider's events (sign-in, failed sign-in, lockout, logout,
--     password / MFA changes, revoked sessions) of a tenant have been copied into Core's audit.audit_event. One row per
--     tenant. Holds no event data: the time of the last copied event and the keys of the events copied at exactly that
--     time (Keycloak reports milliseconds, so several events can share it; the next pass skips those).
SET lock_timeout = '3s';

CREATE TABLE saas.identity_event_cursor (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  last_event_at  timestamptz,
  last_keys      text[]      NOT NULL DEFAULT '{}',
  copied_total   bigint      NOT NULL DEFAULT 0,
  last_run_at    timestamptz,
  last_error     text,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT identity_event_cursor_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT identity_event_cursor_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT identity_event_cursor_total_ck CHECK (copied_total >= 0)
);
COMMENT ON TABLE saas.identity_event_cursor IS
  '[T] Progress of copying the identity provider''s security events of a tenant into audit.audit_event '
  '(BR-CORE-091). No event content.';
COMMENT ON COLUMN saas.identity_event_cursor.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_event_cursor.id IS 'pii:P0';
COMMENT ON COLUMN saas.identity_event_cursor.last_event_at IS 'pii:P0 time of the newest copied event';
COMMENT ON COLUMN saas.identity_event_cursor.last_keys IS
  'pii:P0 sha-256 prefixes of the events copied at last_event_at (dedupe of equal timestamps)';
COMMENT ON COLUMN saas.identity_event_cursor.copied_total IS 'pii:P0 events copied so far';
COMMENT ON COLUMN saas.identity_event_cursor.last_run_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_event_cursor.last_error IS 'pii:P0 technical error of the last pass, no personal data';
COMMENT ON COLUMN saas.identity_event_cursor.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.identity_event_cursor.updated_at IS 'pii:P0';

CALL sys.enable_tenant_rls('saas.identity_event_cursor');
CREATE POLICY platform_all ON saas.identity_event_cursor FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.identity_event_cursor');
GRANT SELECT, INSERT, UPDATE ON saas.identity_event_cursor TO yhrm_app_saas;
GRANT SELECT ON saas.identity_event_cursor TO yhrm_platform;
