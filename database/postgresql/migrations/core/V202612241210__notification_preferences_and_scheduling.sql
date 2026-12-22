-- core (Dev3 core-p2): notification preferences (BR-CORE-072) and scheduling / quiet hours / digest / channel fallback /
-- delivery tracking (BR-CORE-073). Tenant template overrides (BR-CORE-071) need no DDL: a tenant row of
-- core.notification_template shadows the global row in core.v_notification_template_effective (baseline v0.4).
--
-- 1. core.notification_preference: per user and category, the channels the user wants and whether e-mails of the
--    category go into the daily digest. Mandatory categories (SECURITY, WORKFLOW, PAYSLIP, or any category with a
--    mandatory template) keep at least one channel; the service enforces it.
-- 2. core.notification_user_setting: per user quiet hours (local time, Asia/Ho_Chi_Minh), digest time and the
--    fallback channel used when a delivery fails.
-- 3. core.notification_delivery: when an external-channel delivery is due (scheduled send, quiet hours, digest), when
--    it was handed to the SaaS adapter, whether it is part of a digest and which failed delivery it falls back from.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.notification_preference (
  tenant_id    uuid NOT NULL,
  id           uuid NOT NULL DEFAULT sys.uuid_v7(),
  user_id      uuid NOT NULL,
  category     text NOT NULL,
  channels     text[] NOT NULL DEFAULT '{}',
  digest       boolean NOT NULL DEFAULT false,
  created_at   timestamptz NOT NULL DEFAULT now(),
  updated_at   timestamptz NOT NULL DEFAULT now(),
  version      int NOT NULL DEFAULT 0,
  CONSTRAINT notification_preference_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT notification_preference_uq UNIQUE (tenant_id, user_id, category),
  CONSTRAINT notification_preference_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES core.user_account (tenant_id, id),
  CONSTRAINT notification_preference_channels_ck CHECK (channels <@ ARRAY['IN_APP','EMAIL','PUSH','ZALO_ZNS','SMS']::text[])
);
COMMENT ON TABLE core.notification_preference IS 'BR-CORE-072: channels a user wants per notification category';
COMMENT ON COLUMN core.notification_preference.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.notification_preference.id IS 'pii:P0';
COMMENT ON COLUMN core.notification_preference.user_id IS 'pii:P1';
COMMENT ON COLUMN core.notification_preference.category IS 'pii:P0 SECURITY | WORKFLOW | PAYSLIP | REMINDER | ...';
COMMENT ON COLUMN core.notification_preference.channels IS 'pii:P1 enabled channels; empty = category switched off';
COMMENT ON COLUMN core.notification_preference.digest IS 'pii:P1 e-mails of the category go into the daily digest';
COMMENT ON COLUMN core.notification_preference.created_at IS 'pii:P0';
COMMENT ON COLUMN core.notification_preference.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.notification_preference.version IS 'pii:P0';

CREATE TABLE core.notification_user_setting (
  tenant_id        uuid NOT NULL,
  user_id          uuid NOT NULL,
  quiet_from       time,                         -- local time (Asia/Ho_Chi_Minh); both NULL = no quiet hours
  quiet_to         time,
  digest_time      time NOT NULL DEFAULT TIME '08:00',
  fallback_channel text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT notification_user_setting_pk PRIMARY KEY (tenant_id, user_id),
  CONSTRAINT notification_user_setting_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES core.user_account (tenant_id, id),
  CONSTRAINT notification_user_setting_quiet_ck CHECK ((quiet_from IS NULL) = (quiet_to IS NULL)
                                                       AND (quiet_from IS NULL OR quiet_from <> quiet_to)),
  CONSTRAINT notification_user_setting_fallback_ck CHECK (fallback_channel IS NULL
                                                          OR fallback_channel IN ('IN_APP','EMAIL','PUSH','ZALO_ZNS','SMS'))
);
COMMENT ON TABLE core.notification_user_setting IS 'BR-CORE-073: quiet hours, digest time and fallback channel of a user';
COMMENT ON COLUMN core.notification_user_setting.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.notification_user_setting.user_id IS 'pii:P1';
COMMENT ON COLUMN core.notification_user_setting.quiet_from IS 'pii:P1 start of quiet hours (local time)';
COMMENT ON COLUMN core.notification_user_setting.quiet_to IS 'pii:P1 end of quiet hours (local time, exclusive)';
COMMENT ON COLUMN core.notification_user_setting.digest_time IS 'pii:P1 local time the daily digest is sent';
COMMENT ON COLUMN core.notification_user_setting.fallback_channel IS 'pii:P1 channel tried when a delivery fails';
COMMENT ON COLUMN core.notification_user_setting.created_at IS 'pii:P0';
COMMENT ON COLUMN core.notification_user_setting.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.notification_user_setting.version IS 'pii:P0';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['core.notification_preference','core.notification_user_setting'] LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;
GRANT SELECT, INSERT, UPDATE, DELETE ON core.notification_preference, core.notification_user_setting TO yhrm_app_core;

ALTER TABLE core.notification_delivery
  ADD COLUMN scheduled_for         timestamptz,
  ADD COLUMN dispatched_at         timestamptz,
  ADD COLUMN digest                boolean NOT NULL DEFAULT false,
  ADD COLUMN fallback_of_delivery_id uuid;
COMMENT ON COLUMN core.notification_delivery.scheduled_for IS
  'pii:P0 not handed to the adapter before this time (scheduled send, quiet hours, digest); NULL = at once';
COMMENT ON COLUMN core.notification_delivery.dispatched_at IS 'pii:P0 handed to the SaaS delivery adapter';
COMMENT ON COLUMN core.notification_delivery.digest IS 'pii:P0 sent inside the daily digest e-mail';
COMMENT ON COLUMN core.notification_delivery.fallback_of_delivery_id IS 'pii:P0 failed delivery this one replaces';
-- Due deliveries are found through notification_delivery_open_ix (status QUEUED / SENT); no new index here.
