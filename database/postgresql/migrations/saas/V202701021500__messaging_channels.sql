-- saas: Phase-2 messaging channels SMS brandname, Zalo OA / ZNS and push (BR-SAAS-066; decisions D-dev4-09/10/11 of
-- 2026-12-16, [verify-legal] Decree 91/2020 on spam messages and PDPL 2025 on cross-border transfer).
-- Core records one core.notification_delivery per channel the tenant switched on for the event and hands it to the
-- SaaS adapter, which queues a message here (job 'message.Send' of queue 'message') and reports the outcome back.
--   * TRANSACTIONAL notifications only; a promotional text is SUPPRESSED; sending window per tenant and channel
--     (default 07:00-21:00 Vietnam time), outside it the message waits; OTP is exempt.
--   * The phone number is resolved at send time through the ContactPhones SPI (People); an explicit number (OTP)
--     and the text wait envelope-encrypted and are erased when the message is final. No number: SUPPRESSED.
--   * Push carries a generic text and the deep link only; device tokens are personal data (encrypted, hashed for
--     uniqueness). A tenant switches push off with the PUSH channel's enabled flag.
--   * Opt-out per user, channel and category for non-mandatory notifications.
--
-- 1. saas.messaging_channel [T]
-- 2. saas.message [T]
-- 3. saas.push_device [T]
-- 4. saas.message_opt_out [T]
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------- channel settings
CREATE TABLE saas.messaging_channel (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(), -- object id of the row audit
  channel            text        NOT NULL,
  provider_code      text        NOT NULL,
  enabled            boolean     NOT NULL DEFAULT false,
  sender_name        text,                                     -- SMS brandname / Zalo OA id; unused for push
  sender_registered  boolean     NOT NULL DEFAULT false,       -- the tenant declares the brandname registered
  credentials_enc    bytea,                                    -- envelope: JSON object of the provider secrets
  credential_fields  text[]      NOT NULL DEFAULT '{}',
  event_codes        text[]      NOT NULL DEFAULT '{}',        -- notification events carried by the channel
  window_start       time        NOT NULL DEFAULT '07:00',     -- Asia/Ho_Chi_Minh
  window_end         time        NOT NULL DEFAULT '21:00',
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT messaging_channel_pk PRIMARY KEY (tenant_id, channel),
  CONSTRAINT messaging_channel_id_uq UNIQUE (tenant_id, id),
  CONSTRAINT messaging_channel_channel_ck CHECK (channel IN ('SMS','ZALO_ZNS','PUSH')),
  CONSTRAINT messaging_channel_provider_ck CHECK (provider_code ~ '^[a-z][a-z0-9-]{1,40}$'),
  CONSTRAINT messaging_channel_window_ck CHECK (window_start < window_end),
  CONSTRAINT messaging_channel_sender_ck CHECK (sender_name IS NULL OR length(btrim(sender_name)) BETWEEN 1 AND 40)
);
COMMENT ON TABLE saas.messaging_channel IS '[T] SMS / Zalo ZNS / push channel settings of a tenant (BR-SAAS-066).';
COMMENT ON COLUMN saas.messaging_channel.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.id IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.channel IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.provider_code IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.enabled IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.sender_name IS 'pii:P0 brandname / OA id';
COMMENT ON COLUMN saas.messaging_channel.sender_registered IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.credentials_enc IS 'pii:P3 provider credentials, envelope-encrypted';
COMMENT ON COLUMN saas.messaging_channel.credential_fields IS 'pii:P0 names of the credential fields set';
COMMENT ON COLUMN saas.messaging_channel.event_codes IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.window_start IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.window_end IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.messaging_channel.updated_by IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.messaging_channel.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.messaging_channel');
GRANT SELECT, INSERT, UPDATE ON saas.messaging_channel TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- messages
CREATE TABLE saas.message (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  channel            text        NOT NULL,
  purpose            text        NOT NULL DEFAULT 'NOTIFICATION',
  delivery_id        uuid,                                     -- core.notification_delivery (soft)
  recipient_user_id  uuid,                                     -- core.user_account (soft)
  employment_id      uuid,                                     -- hr.employment (soft)
  event_code         text,
  category           text,
  locale             text,
  deep_link          text,
  content_enc        bytea,                                    -- envelope: {"to"?, "text"}; erased when final
  recipient_masked   text,
  status             text        NOT NULL DEFAULT 'QUEUED',
  suppressed_reason  text,
  provider_code      text,
  provider_message_id text,
  attempts           int         NOT NULL DEFAULT 0,
  last_error         text,
  not_before         timestamptz,                              -- waiting for the sending window
  job_id             uuid,                                     -- saas.job (same schema, soft)
  created_at         timestamptz NOT NULL DEFAULT now(),
  sent_at            timestamptz,
  finished_at        timestamptz,
  CONSTRAINT message_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT message_channel_ck CHECK (channel IN ('SMS','ZALO_ZNS','PUSH')),
  CONSTRAINT message_purpose_ck CHECK (purpose IN ('NOTIFICATION','OTP','TRANSACTIONAL')),
  CONSTRAINT message_status_ck CHECK (status IN ('QUEUED','SENT','DELIVERED','FAILED','SUPPRESSED')),
  CONSTRAINT message_content_ck CHECK (status = 'QUEUED' OR content_enc IS NULL),
  CONSTRAINT message_suppressed_ck CHECK ((status = 'SUPPRESSED') = (suppressed_reason IS NOT NULL))
);
CREATE INDEX message_log_ix ON saas.message (tenant_id, created_at DESC);
CREATE INDEX message_delivery_ix ON saas.message (tenant_id, delivery_id);
COMMENT ON TABLE saas.message IS '[T] SMS / Zalo ZNS / push messages and their status (BR-SAAS-066).';
COMMENT ON COLUMN saas.message.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.message.id IS 'pii:P0';
COMMENT ON COLUMN saas.message.channel IS 'pii:P0';
COMMENT ON COLUMN saas.message.purpose IS 'pii:P0';
COMMENT ON COLUMN saas.message.delivery_id IS 'pii:P0';
COMMENT ON COLUMN saas.message.recipient_user_id IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.message.employment_id IS 'pii:P1';
COMMENT ON COLUMN saas.message.event_code IS 'pii:P0';
COMMENT ON COLUMN saas.message.category IS 'pii:P0';
COMMENT ON COLUMN saas.message.locale IS 'pii:P0';
COMMENT ON COLUMN saas.message.deep_link IS 'pii:P1';
COMMENT ON COLUMN saas.message.content_enc IS 'pii:P2 recipient number / text, envelope-encrypted, erased when final';
COMMENT ON COLUMN saas.message.recipient_masked IS 'pii:P1 masked number (last digits)';
COMMENT ON COLUMN saas.message.status IS 'pii:P0';
COMMENT ON COLUMN saas.message.suppressed_reason IS 'pii:P0';
COMMENT ON COLUMN saas.message.provider_code IS 'pii:P0';
COMMENT ON COLUMN saas.message.provider_message_id IS 'pii:P0';
COMMENT ON COLUMN saas.message.attempts IS 'pii:P0';
COMMENT ON COLUMN saas.message.last_error IS 'pii:P1';
COMMENT ON COLUMN saas.message.not_before IS 'pii:P0';
COMMENT ON COLUMN saas.message.job_id IS 'pii:P0';
COMMENT ON COLUMN saas.message.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.message.sent_at IS 'pii:P0';
COMMENT ON COLUMN saas.message.finished_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.message');
GRANT SELECT, INSERT, UPDATE ON saas.message TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- push devices
CREATE TABLE saas.push_device (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  user_account_id    uuid        NOT NULL,                     -- core.user_account (soft)
  platform           text        NOT NULL,
  token_enc          bytea       NOT NULL,
  token_hash         text        NOT NULL,                     -- SHA-256 hex, uniqueness only
  created_at         timestamptz NOT NULL DEFAULT now(),
  last_seen_at       timestamptz NOT NULL DEFAULT now(),
  revoked_at         timestamptz,
  CONSTRAINT push_device_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT push_device_platform_ck CHECK (platform IN ('ANDROID','IOS','WEB'))
);
CREATE UNIQUE INDEX push_device_token_uq ON saas.push_device (tenant_id, token_hash) WHERE revoked_at IS NULL;
CREATE INDEX push_device_user_ix ON saas.push_device (tenant_id, user_account_id) WHERE revoked_at IS NULL;
COMMENT ON TABLE saas.push_device IS '[T] Push device tokens of users (BR-SAAS-066, D-dev4-09).';
COMMENT ON COLUMN saas.push_device.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.push_device.id IS 'pii:P0';
COMMENT ON COLUMN saas.push_device.user_account_id IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.push_device.platform IS 'pii:P0';
COMMENT ON COLUMN saas.push_device.token_enc IS 'pii:P2 device token, envelope-encrypted';
COMMENT ON COLUMN saas.push_device.token_hash IS 'pii:P1 SHA-256 of the device token';
COMMENT ON COLUMN saas.push_device.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.push_device.last_seen_at IS 'pii:P0';
COMMENT ON COLUMN saas.push_device.revoked_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.push_device');
GRANT SELECT, INSERT, UPDATE ON saas.push_device TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------- opt-out
CREATE TABLE saas.message_opt_out (
  tenant_id          uuid        NOT NULL,
  user_account_id    uuid        NOT NULL,                     -- core.user_account (soft)
  channel            text        NOT NULL,
  category           text        NOT NULL,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT message_opt_out_pk PRIMARY KEY (tenant_id, user_account_id, channel, category),
  CONSTRAINT message_opt_out_channel_ck CHECK (channel IN ('SMS','ZALO_ZNS','PUSH')),
  CONSTRAINT message_opt_out_category_ck CHECK (category ~ '^[A-Z][A-Z_]{1,40}$')
);
COMMENT ON TABLE saas.message_opt_out IS '[T] Channels a user switched off per non-mandatory category (BR-SAAS-066).';
COMMENT ON COLUMN saas.message_opt_out.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.message_opt_out.user_account_id IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.message_opt_out.channel IS 'pii:P0';
COMMENT ON COLUMN saas.message_opt_out.category IS 'pii:P0';
COMMENT ON COLUMN saas.message_opt_out.created_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.message_opt_out');
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.message_opt_out TO yhrm_app_saas;
