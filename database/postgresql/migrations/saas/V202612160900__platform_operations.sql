-- saas: platform operations (EP-SAAS-10), system e-mail (US-SAAS-058), translation review (US-SAAS-056) and the
-- legal-parameter key format (US-SAAS-035 / 036).
--
--   * legal_param_definition_key_ck also accepts lower-case segments: the keys the modules already read
--     (insurance.multi_contract_rule, contract.*, separation.* ... BRD PR-06, R3-03) must be definable in a real pack
--     (SKILL "known conflicts" #8). Upper-case keys stay valid.
--   * mail_sender [T]      : the tenant's sender identity (display name, reply-to) for system e-mail (BR-SAAS-066).
--   * mail_message [T]     : one queued e-mail of the SaaS delivery adapter; the job (queue 'mail', mail.Send) holds a
--                            pointer only. Address, subject and body are cleared once the message is final.
--   * tenant_quota [T]     : operator-set per-tenant quotas (US-SAAS-075, NFR-SAAS-005); defaults come from config.
--   * tenant_release_ring [T], feature_toggle_choice [T]: release rings and tenant opt-ins of configured calculation
--                            toggles (US-SAAS-072, NFR-SAAS-015, R2-19: toggles are configuration in P1).
--   * release_notice [G]   : release notes and maintenance notices (US-SAAS-073), written by operators only.
--   * support_ticket [T], support_ticket_event [T]: in-app support tickets with SLA clock (US-SAAS-074, NFR-SAAS-020).
--   * translation_entry [G]: reviewed vi/en texts imported per module (US-SAAS-056).
SET lock_timeout = '3s';

-- ---------------------------------------------------------------------------------------------- legal key format
ALTER TABLE saas.legal_param_definition DROP CONSTRAINT legal_param_definition_key_ck;
ALTER TABLE saas.legal_param_definition ADD CONSTRAINT legal_param_definition_key_ck
  CHECK (param_key ~ '^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)*$') NOT VALID;
ALTER TABLE saas.legal_param_definition VALIDATE CONSTRAINT legal_param_definition_key_ck;

-- ---------------------------------------------------------------------------------------------- system e-mail
CREATE TABLE saas.mail_sender (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  display_name  text        NOT NULL,
  reply_to      text,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    uuid,
  CONSTRAINT mail_sender_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT mail_sender_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT mail_sender_name_ck CHECK (length(btrim(display_name)) BETWEEN 1 AND 100
                                        AND display_name !~ '[<>"@\r\n]'),
  CONSTRAINT mail_sender_reply_ck CHECK (reply_to IS NULL OR reply_to ~ '^[^@\s<>"]+@[^@\s<>"]+\.[^@\s<>"]+$')
);
COMMENT ON TABLE saas.mail_sender IS '[T] Sender identity of the tenant''s system e-mail (BR-SAAS-066, US-SAAS-058).';
COMMENT ON COLUMN saas.mail_sender.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender.id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender.display_name IS 'pii:P1 company name shown as the From display name';
COMMENT ON COLUMN saas.mail_sender.reply_to IS 'pii:P1 company mailbox for replies';
COMMENT ON COLUMN saas.mail_sender.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender.updated_by IS 'pii:P1 core.user_account (soft)';

CREATE TABLE saas.mail_message (
  tenant_id            uuid        NOT NULL,
  id                   uuid        NOT NULL DEFAULT sys.uuid_v7(),
  delivery_id          uuid,                                   -- core.notification_delivery (soft)
  to_address           text,                                   -- cleared when final
  to_masked            text        NOT NULL,
  subject              text,                                   -- cleared when final
  body                 text,                                   -- cleared when final
  body_format          text        NOT NULL DEFAULT 'TEXT',
  attachment           jsonb,                                  -- {documentId, fileName, mediaType, sha256}
  status               text        NOT NULL DEFAULT 'QUEUED',
  attempts             int         NOT NULL DEFAULT 0,
  job_id               uuid,
  provider_message_id  text,
  last_error           text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  sent_at              timestamptz,
  finished_at          timestamptz,
  CONSTRAINT mail_message_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT mail_message_status_ck CHECK (status IN ('QUEUED','SENT','FAILED','BOUNCED','CANCELLED')),
  CONSTRAINT mail_message_format_ck CHECK (body_format IN ('TEXT','HTML')),
  CONSTRAINT mail_message_content_ck CHECK (status <> 'QUEUED' OR (to_address IS NOT NULL AND body IS NOT NULL))
);
CREATE INDEX mail_message_sent_ix ON saas.mail_message (tenant_id, sent_at) WHERE sent_at IS NOT NULL;
CREATE INDEX mail_message_delivery_ix ON saas.mail_message (tenant_id, delivery_id);
CREATE INDEX mail_message_provider_ix ON saas.mail_message (provider_message_id) WHERE provider_message_id IS NOT NULL;
COMMENT ON TABLE saas.mail_message IS
  '[T] E-mail queued by the SaaS delivery adapter (BR-SAAS-066). The mail.Send job carries only the message id.';
COMMENT ON COLUMN saas.mail_message.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.delivery_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.to_address IS 'pii:P2 recipient address, cleared once the message is final';
COMMENT ON COLUMN saas.mail_message.to_masked IS 'pii:P1 n***@domain';
COMMENT ON COLUMN saas.mail_message.subject IS 'pii:P2 cleared once the message is final';
COMMENT ON COLUMN saas.mail_message.body IS 'pii:P2 template text (no P3, no amounts: BR-CORE-074), cleared once final';
COMMENT ON COLUMN saas.mail_message.body_format IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.attachment IS 'pii:P1 document reference only, never the file';
COMMENT ON COLUMN saas.mail_message.status IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.attempts IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.job_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.provider_message_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.last_error IS 'pii:P1';
COMMENT ON COLUMN saas.mail_message.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.sent_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_message.finished_at IS 'pii:P0';

-- ---------------------------------------------------------------------------------------------- quotas
CREATE TABLE saas.tenant_quota (
  tenant_id    uuid        NOT NULL,
  id           uuid        NOT NULL DEFAULT sys.uuid_v7(),
  quota_key    text        NOT NULL,
  limit_value  int         NOT NULL,
  reason       text        NOT NULL,
  updated_at   timestamptz NOT NULL DEFAULT now(),
  updated_by   uuid,                                           -- operator id
  CONSTRAINT tenant_quota_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_quota_key_uq UNIQUE (tenant_id, quota_key),
  CONSTRAINT tenant_quota_key_ck CHECK (quota_key ~ '^quota\.[a-z_]+$'),
  CONSTRAINT tenant_quota_value_ck CHECK (limit_value >= 0),
  CONSTRAINT tenant_quota_reason_ck CHECK (length(btrim(reason)) > 0)
);
COMMENT ON TABLE saas.tenant_quota IS '[T] Operator-set quota of a noisy tenant (US-SAAS-075); no row = configured default.';
COMMENT ON COLUMN saas.tenant_quota.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_quota.id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_quota.quota_key IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_quota.limit_value IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_quota.reason IS 'pii:P1';
COMMENT ON COLUMN saas.tenant_quota.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_quota.updated_by IS 'pii:P1 operator id';

-- ---------------------------------------------------------------------------------------------- rings and toggles
CREATE TABLE saas.tenant_release_ring (
  tenant_id    uuid        NOT NULL,
  id           uuid        NOT NULL DEFAULT sys.uuid_v7(),
  ring         text        NOT NULL,
  reason       text        NOT NULL,
  assigned_at  timestamptz NOT NULL DEFAULT now(),
  assigned_by  uuid,                                           -- operator id
  CONSTRAINT tenant_release_ring_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_release_ring_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT tenant_release_ring_ck CHECK (ring IN ('PILOT','EARLY','GENERAL'))
);
COMMENT ON TABLE saas.tenant_release_ring IS '[T] Release ring of a tenant (US-SAAS-072); no row = GENERAL.';
COMMENT ON COLUMN saas.tenant_release_ring.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_release_ring.id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_release_ring.ring IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_release_ring.reason IS 'pii:P1';
COMMENT ON COLUMN saas.tenant_release_ring.assigned_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_release_ring.assigned_by IS 'pii:P1 operator id';

CREATE TABLE saas.feature_toggle_choice (
  tenant_id    uuid        NOT NULL,
  id           uuid        NOT NULL DEFAULT sys.uuid_v7(),
  toggle_key   text        NOT NULL,
  opted_in     boolean     NOT NULL,
  decided_at   timestamptz NOT NULL DEFAULT now(),
  decided_by   uuid,                                           -- core.user_account (soft)
  CONSTRAINT feature_toggle_choice_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT feature_toggle_choice_uq UNIQUE (tenant_id, toggle_key),
  CONSTRAINT feature_toggle_choice_key_ck CHECK (toggle_key ~ '^[a-z]+(\.[a-z0-9_]+)+$')
);
COMMENT ON TABLE saas.feature_toggle_choice IS '[T] A tenant''s early opt-in to a configured calculation toggle (US-SAAS-072).';
COMMENT ON COLUMN saas.feature_toggle_choice.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.feature_toggle_choice.id IS 'pii:P0';
COMMENT ON COLUMN saas.feature_toggle_choice.toggle_key IS 'pii:P0';
COMMENT ON COLUMN saas.feature_toggle_choice.opted_in IS 'pii:P0';
COMMENT ON COLUMN saas.feature_toggle_choice.decided_at IS 'pii:P0';
COMMENT ON COLUMN saas.feature_toggle_choice.decided_by IS 'pii:P1 core.user_account (soft)';

-- ---------------------------------------------------------------------------------------------- release notices [G]
CREATE TABLE saas.release_notice (
  id                  uuid        NOT NULL DEFAULT sys.uuid_v7(),
  kind                text        NOT NULL,                    -- RELEASE_NOTE | MAINTENANCE
  version_label       text,
  title_vi            text        NOT NULL,
  title_en            text        NOT NULL,
  body_vi             text        NOT NULL,
  body_en             text        NOT NULL,
  starts_at           timestamptz NOT NULL,                    -- release time, or maintenance window start
  ends_at             timestamptz,                             -- maintenance window end
  status              text        NOT NULL DEFAULT 'DRAFT',
  warnings            jsonb       NOT NULL DEFAULT '[]'::jsonb,
  short_notice_reason text,
  published_at        timestamptz,
  published_by        uuid,
  cancelled_at        timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  created_by          uuid,
  CONSTRAINT release_notice_pk PRIMARY KEY (id),
  CONSTRAINT release_notice_kind_ck CHECK (kind IN ('RELEASE_NOTE','MAINTENANCE')),
  CONSTRAINT release_notice_status_ck CHECK (status IN ('DRAFT','PUBLISHED','CANCELLED')),
  CONSTRAINT release_notice_window_ck CHECK ((kind = 'MAINTENANCE') = (ends_at IS NOT NULL)
                                             AND (ends_at IS NULL OR ends_at > starts_at)),
  CONSTRAINT release_notice_published_ck CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL)
);
CREATE INDEX release_notice_published_ix ON saas.release_notice (starts_at) WHERE status = 'PUBLISHED';
COMMENT ON TABLE saas.release_notice IS
  '[G] Release note or maintenance notice for every tenant (US-SAAS-073, NFR-SAAS-015, NFR-SAAS-001); operators write.';

-- ---------------------------------------------------------------------------------------------- support tickets [T]
CREATE SEQUENCE saas.support_ticket_no_seq;

CREATE TABLE saas.support_ticket (
  tenant_id              uuid        NOT NULL,
  id                     uuid        NOT NULL DEFAULT sys.uuid_v7(),
  ticket_no              text        NOT NULL,
  severity               text        NOT NULL,                 -- S1 (down) .. S4 (question)
  module_code            text        NOT NULL,
  subject                text        NOT NULL,
  description            text        NOT NULL,
  locale                 text        NOT NULL,
  context                jsonb       NOT NULL DEFAULT '{}'::jsonb,
  status                 text        NOT NULL DEFAULT 'OPEN',
  created_by             uuid        NOT NULL,                 -- core.user_account (soft)
  created_at             timestamptz NOT NULL DEFAULT now(),
  first_response_due_at  timestamptz NOT NULL,
  resolution_due_at      timestamptz NOT NULL,
  first_response_at      timestamptz,
  resolved_at            timestamptz,
  closed_at              timestamptz,
  assigned_operator_id   uuid,
  updated_at             timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT support_ticket_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT support_ticket_no_uq UNIQUE (ticket_no),
  CONSTRAINT support_ticket_severity_ck CHECK (severity IN ('S1','S2','S3','S4')),
  CONSTRAINT support_ticket_locale_ck CHECK (locale IN ('vi-VN','en-US')),
  CONSTRAINT support_ticket_status_ck CHECK (status IN ('OPEN','IN_PROGRESS','WAITING_CUSTOMER','RESOLVED','CLOSED'))
);
CREATE INDEX support_ticket_open_ix ON saas.support_ticket (status, resolution_due_at) WHERE status NOT IN ('RESOLVED','CLOSED');
COMMENT ON TABLE saas.support_ticket IS
  '[T] In-app support ticket with SLA clock (US-SAAS-074, NFR-SAAS-020); ticket_no is quoted by support grants.';
COMMENT ON COLUMN saas.support_ticket.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.id IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.ticket_no IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.severity IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.module_code IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.subject IS 'pii:P2 free text of the reporter';
COMMENT ON COLUMN saas.support_ticket.description IS 'pii:P2 free text of the reporter (the form warns against P3 data)';
COMMENT ON COLUMN saas.support_ticket.locale IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.context IS 'pii:P1 technical context only: page, app version, request id, browser';
COMMENT ON COLUMN saas.support_ticket.status IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.created_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.support_ticket.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.first_response_due_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.resolution_due_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.first_response_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.resolved_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.closed_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket.assigned_operator_id IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.support_ticket.updated_at IS 'pii:P0';

CREATE TABLE saas.support_ticket_event (
  tenant_id    uuid        NOT NULL,
  id           uuid        NOT NULL DEFAULT sys.uuid_v7(),
  ticket_id    uuid        NOT NULL,
  actor_type   text        NOT NULL,                           -- USER | OPERATOR
  actor_id     uuid,
  kind         text        NOT NULL,                           -- COMMENT | STATUS
  status_to    text,
  body         text,
  created_at   timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT support_ticket_event_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT support_ticket_event_ticket_fk FOREIGN KEY (tenant_id, ticket_id) REFERENCES saas.support_ticket (tenant_id, id),
  CONSTRAINT support_ticket_event_actor_ck CHECK (actor_type IN ('USER','OPERATOR')),
  CONSTRAINT support_ticket_event_kind_ck CHECK (kind IN ('COMMENT','STATUS')
                                                 AND (kind <> 'STATUS' OR status_to IS NOT NULL)
                                                 AND (kind <> 'COMMENT' OR body IS NOT NULL))
);
CREATE INDEX support_ticket_event_ticket_ix ON saas.support_ticket_event (tenant_id, ticket_id, created_at);
COMMENT ON TABLE saas.support_ticket_event IS '[T] Conversation and status history of a support ticket (append-only).';
COMMENT ON COLUMN saas.support_ticket_event.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.id IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.ticket_id IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.actor_type IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.actor_id IS 'pii:P1 user or operator id';
COMMENT ON COLUMN saas.support_ticket_event.kind IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.status_to IS 'pii:P0';
COMMENT ON COLUMN saas.support_ticket_event.body IS 'pii:P2 free text';
COMMENT ON COLUMN saas.support_ticket_event.created_at IS 'pii:P0';
CREATE TRIGGER trg_append_only BEFORE UPDATE OR DELETE ON saas.support_ticket_event
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();

-- ---------------------------------------------------------------------------------------------- translations [G]
CREATE TABLE saas.translation_entry (
  module_code  text        NOT NULL,
  msg_key      text        NOT NULL,
  text_vi      text        NOT NULL,
  text_en      text        NOT NULL,
  reviewed_at  timestamptz NOT NULL DEFAULT now(),
  reviewed_by  uuid,                                           -- operator id
  import_ref   text        NOT NULL,                           -- reviewer's batch / file name
  CONSTRAINT translation_entry_pk PRIMARY KEY (module_code, msg_key),
  CONSTRAINT translation_entry_module_ck CHECK (module_code IN ('saas','core','hr','att','pay','rec'))
);
COMMENT ON TABLE saas.translation_entry IS
  '[G] Reviewed vi/en text of a module''s message key, imported from an external review (US-SAAS-056).';

-- ---------------------------------------------------------------------------------------------- RLS and grants
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.mail_sender','saas.mail_message','saas.tenant_quota','saas.tenant_release_ring',
                           'saas.feature_toggle_choice','saas.support_ticket','saas.support_ticket_event']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    EXECUTE format('CREATE POLICY platform_all ON %s FOR ALL TO yhrm_platform USING (true) WITH CHECK (true)', t);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON saas.mail_sender, saas.mail_message, saas.feature_toggle_choice,
      saas.support_ticket TO yhrm_app_saas;
GRANT SELECT, INSERT ON saas.support_ticket_event TO yhrm_app_saas;
GRANT SELECT ON saas.tenant_quota, saas.tenant_release_ring, saas.release_notice, saas.translation_entry
      TO yhrm_app_saas;
GRANT USAGE ON SEQUENCE saas.support_ticket_no_seq TO yhrm_app_saas;

GRANT SELECT, INSERT, UPDATE ON saas.tenant_quota, saas.tenant_release_ring, saas.release_notice,
      saas.support_ticket, saas.translation_entry, saas.mail_message TO yhrm_platform;
GRANT SELECT ON saas.mail_sender, saas.feature_toggle_choice TO yhrm_platform;
GRANT DELETE ON saas.tenant_quota TO yhrm_platform;                           -- back to the configured default
GRANT SELECT, INSERT ON saas.support_ticket_event TO yhrm_platform;
GRANT INSERT ON saas.platform_audit_event TO yhrm_platform;

-- Tenant job monitor (US-SAAS-071): a tenant may retry / cancel its own jobs; the worker id is cleared on retry.
GRANT UPDATE (worker_id) ON saas.job TO yhrm_app_saas;
