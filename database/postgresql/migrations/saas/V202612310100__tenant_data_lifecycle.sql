-- saas: tenant data lifecycle, Phase 2 (P8 offboarding; BR-SAAS-018/019, NFR-SAAS-019; BR-SAAS-082 retention job;
-- BR-SAAS-053 asynchronous exports; BR-SAAS-048 scheduled reports).
--   * saas.tenant_data_policy: which tenant tables the full export and the purge skip (vendor records, technical rows).
--   * saas.legal_hold: holds that stop the tenant purge (TENANT) or the retention job (CATEGORY / SUBJECT).
--   * saas.tenant_export: the full tenant export (offboarding), its archive, link expiry and downloads.
--   * saas.tenant_purge_run: the purge, two operators (planned by one, approved by another), row counts, certificate.
--   * saas.retention_run / retention_run_item: each run of the retention job per tenant, dry run or applied.
--   * saas.report_export / report_schedule: asynchronous report exports and scheduled reports.
--   * SECURITY DEFINER functions owned by yhrm_owner (BYPASSRLS, owner of every table), executable by yhrm_platform
--     only: the table plan of a tenant (export / purge order by FK depth), the rows of one table of ONE tenant as
--     jsonb (no bytea, no P3 column), row counts, and the batched purge DELETE. The purge function refuses to run
--     unless the purge window is open (ops granted yhrm_purger to yhrm_owner, D9, DESIGN §3.7), the tenant is
--     TERMINATED, its purge date passed and no TENANT legal hold is active; it deletes only WHERE tenant_id = the
--     tenant, and sys.purge_bypass() lets the append-only triggers allow DELETE for that tenant only.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------------------------
-- Which tables the export / purge leave out  [G, platform-maintained]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_data_policy (
  table_name   text        NOT NULL,                     -- schema.table
  exportable   boolean     NOT NULL,
  purgeable    boolean     NOT NULL,
  reason       text        NOT NULL,
  created_at   timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_data_policy_pk PRIMARY KEY (table_name),
  CONSTRAINT tenant_data_policy_name_ck CHECK (table_name ~ '^[a-z_]+\.[a-z0-9_]+$')
);
COMMENT ON TABLE saas.tenant_data_policy IS
  '[G] Exceptions for the full tenant export and the tenant purge (BR-SAAS-018/019). Tables not listed are exported '
  'and purged. The audit schema is never purged whatever this table says.';
COMMENT ON COLUMN saas.tenant_data_policy.table_name IS 'pii:P0 schema.table';
COMMENT ON COLUMN saas.tenant_data_policy.exportable IS 'pii:P0 part of the full tenant export';
COMMENT ON COLUMN saas.tenant_data_policy.purgeable IS 'pii:P0 deleted by the tenant purge';
COMMENT ON COLUMN saas.tenant_data_policy.reason IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_data_policy.created_at IS 'pii:P0';
ALTER TABLE saas.tenant_data_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.tenant_data_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.tenant_data_policy FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT ON saas.tenant_data_policy TO yhrm_platform;

INSERT INTO saas.tenant_data_policy (table_name, exportable, purgeable, reason) VALUES
  ('saas.platform_audit_event',       false, false, 'Vendor record: platform audit chain, holds the purge certificate'),
  ('saas.tenant_state_transition',    false, false, 'Vendor record: lifecycle history of the contract'),
  ('saas.invoice',                    true,  false, 'Vendor accounting record (Accounting Law 2015, >= 10 years) [verify-legal]'),
  ('saas.invoice_line',               true,  false, 'Vendor accounting record [verify-legal]'),
  ('saas.usage_record',               true,  false, 'Vendor accounting record: billable counts behind the invoices [verify-legal]'),
  ('saas.subscription',               true,  false, 'Vendor contract record [verify-legal]'),
  ('saas.subscription_item',          true,  false, 'Vendor contract record [verify-legal]'),
  ('saas.billing_party',              true,  false, 'Vendor accounting record: invoice buyer [verify-legal]'),
  ('saas.billing_party_legal_entity', true,  false, 'Vendor accounting record [verify-legal]'),
  ('saas.tenant_export',              false, false, 'Evidence of the offboarding export (archive deleted by the purge)'),
  ('saas.tenant_purge_run',           false, false, 'Evidence of the purge'),
  ('saas.legal_hold',                 true,  false, 'Evidence of legal holds'),
  ('saas.job',                        false, true,  'Technical: job queue'),
  ('saas.tenant_key',                 false, true,  'Keyring: never exported; destroyed with the tenant (crypto-shred)'),
  ('saas.subject_key',                false, true,  'Keyring: never exported; destroyed with the tenant (crypto-shred)'),
  ('saas.owner_activation',           false, true,  'Technical: single-use activation links');

-- ---------------------------------------------------------------------------------------------------------------
-- Legal holds  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.legal_hold (
  tenant_id       uuid        NOT NULL,
  id              uuid        NOT NULL DEFAULT sys.uuid_v7(),
  scope           text        NOT NULL,                  -- TENANT | CATEGORY | SUBJECT
  data_category   text,                                  -- retention_policy.data_category (CATEGORY)
  subject_type    text,                                  -- PERSON | CANDIDATE (SUBJECT)
  subject_id      uuid,                                  -- soft ref (SUBJECT)
  reason          text        NOT NULL,
  reference       text,                                  -- case / authority letter number
  placed_by_type  text        NOT NULL,                  -- OPERATOR | USER
  placed_by       uuid,
  placed_at       timestamptz NOT NULL DEFAULT now(),
  released_at     timestamptz,
  released_by     uuid,
  release_reason  text,
  CONSTRAINT legal_hold_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT legal_hold_scope_ck CHECK (
       (scope = 'TENANT'   AND data_category IS NULL AND subject_id IS NULL)
    OR (scope = 'CATEGORY' AND data_category IS NOT NULL AND subject_id IS NULL)
    OR (scope = 'SUBJECT'  AND subject_type IN ('PERSON','CANDIDATE') AND subject_id IS NOT NULL)),
  CONSTRAINT legal_hold_actor_ck CHECK (placed_by_type IN ('OPERATOR','USER')),
  CONSTRAINT legal_hold_reason_ck CHECK (length(btrim(reason)) > 0),
  CONSTRAINT legal_hold_release_ck CHECK ((released_at IS NULL) = (release_reason IS NULL))
);
COMMENT ON TABLE saas.legal_hold IS
  '[T] Legal holds (P8 exception, BR-SAAS-019/082): TENANT stops the tenant purge, CATEGORY / SUBJECT stop the '
  'retention job for that data. Released, never deleted.';
COMMENT ON COLUMN saas.legal_hold.scope IS 'pii:P0 TENANT | CATEGORY | SUBJECT';
COMMENT ON COLUMN saas.legal_hold.data_category IS 'pii:P0 retention data category';
COMMENT ON COLUMN saas.legal_hold.subject_type IS 'pii:P0';
COMMENT ON COLUMN saas.legal_hold.subject_id IS 'pii:P1 data subject (soft ref)';
COMMENT ON COLUMN saas.legal_hold.reason IS 'pii:P1 why (no personal data expected)';
COMMENT ON COLUMN saas.legal_hold.reference IS 'pii:P1 case / authority reference';
COMMENT ON COLUMN saas.legal_hold.placed_by_type IS 'pii:P0';
COMMENT ON COLUMN saas.legal_hold.placed_by IS 'pii:P1 operator or user account (soft)';
COMMENT ON COLUMN saas.legal_hold.placed_at IS 'pii:P0';
COMMENT ON COLUMN saas.legal_hold.released_at IS 'pii:P0';
COMMENT ON COLUMN saas.legal_hold.released_by IS 'pii:P1';
COMMENT ON COLUMN saas.legal_hold.release_reason IS 'pii:P1';
CREATE INDEX legal_hold_active_ix ON saas.legal_hold (tenant_id, scope) WHERE released_at IS NULL;
CALL sys.enable_tenant_rls('saas.legal_hold');
CREATE POLICY platform_all ON saas.legal_hold FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.legal_hold TO yhrm_app_saas, yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Full tenant export  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_export (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  trigger_type       text        NOT NULL,               -- OWNER_REQUEST | OPERATOR | CONTRACT_END
  status             text        NOT NULL DEFAULT 'REQUESTED',
  requested_by_user  uuid,
  requested_by_operator uuid,
  reason             text,
  requested_at       timestamptz NOT NULL DEFAULT now(),
  due_at             timestamptz NOT NULL,                -- requested_at + 72 h (BR-SAAS-018)
  started_at         timestamptz,
  completed_at       timestamptz,
  attempts           int         NOT NULL DEFAULT 0,
  format_version     text,
  object_key         text,
  file_name          text,
  sha256             text,
  size_bytes         bigint,
  table_count        int,
  row_count          bigint,
  document_count     int,
  passphrase         text,                                -- cleared when the link expires
  expires_at         timestamptz,
  download_count     int         NOT NULL DEFAULT 0,
  last_downloaded_at timestamptz,
  error              text,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT tenant_export_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_export_trigger_ck CHECK (trigger_type IN ('OWNER_REQUEST','OPERATOR','CONTRACT_END')),
  CONSTRAINT tenant_export_status_ck CHECK (status IN ('REQUESTED','RUNNING','READY','FAILED','EXPIRED')),
  CONSTRAINT tenant_export_ready_ck CHECK (status <> 'READY' OR (object_key IS NOT NULL AND expires_at IS NOT NULL))
);
COMMENT ON TABLE saas.tenant_export IS
  '[T] Full export of a tenant''s data (P8a, BR-SAAS-018, NFR-SAAS-019): JSON Lines per table + data dictionary + '
  'documents in a ZIP, encrypted (OpenSSL aes-256-cbc / PBKDF2), downloadable until expires_at.';
COMMENT ON COLUMN saas.tenant_export.trigger_type IS 'pii:P0 OWNER_REQUEST | OPERATOR | CONTRACT_END';
COMMENT ON COLUMN saas.tenant_export.status IS 'pii:P0 REQUESTED | RUNNING | READY | FAILED | EXPIRED';
COMMENT ON COLUMN saas.tenant_export.requested_by_user IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.tenant_export.requested_by_operator IS 'pii:P1 platform operator';
COMMENT ON COLUMN saas.tenant_export.reason IS 'pii:P1';
COMMENT ON COLUMN saas.tenant_export.requested_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.due_at IS 'pii:P0 delivery deadline (72 h)';
COMMENT ON COLUMN saas.tenant_export.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.completed_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.attempts IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.format_version IS 'pii:P0 e.g. yhrm-tenant-export/1';
COMMENT ON COLUMN saas.tenant_export.object_key IS 'pii:P0 object key of the encrypted archive';
COMMENT ON COLUMN saas.tenant_export.file_name IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.sha256 IS 'pii:P0 of the encrypted archive';
COMMENT ON COLUMN saas.tenant_export.size_bytes IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.table_count IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.row_count IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.document_count IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.passphrase IS 'pii:P3 secret that decrypts the archive; shown to the owner, cleared at expiry';
COMMENT ON COLUMN saas.tenant_export.expires_at IS 'pii:P0 end of the download window';
COMMENT ON COLUMN saas.tenant_export.download_count IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.last_downloaded_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.error IS 'pii:P0 technical error (no data)';
COMMENT ON COLUMN saas.tenant_export.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_export.version IS 'pii:P0';
CREATE INDEX tenant_export_open_ix ON saas.tenant_export (status, requested_at) WHERE status IN ('REQUESTED','RUNNING');
CALL sys.enable_tenant_rls('saas.tenant_export');
CREATE POLICY platform_all ON saas.tenant_export FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.tenant_export');
GRANT SELECT, INSERT, UPDATE ON saas.tenant_export TO yhrm_app_saas, yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Tenant purge runs  [P]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_purge_run (
  tenant_id        uuid        NOT NULL,
  id               uuid        NOT NULL DEFAULT sys.uuid_v7(),
  status           text        NOT NULL DEFAULT 'PLANNED',
  reason           text        NOT NULL,
  planned_by       uuid        NOT NULL,
  planned_at       timestamptz NOT NULL DEFAULT now(),
  approved_by      uuid,
  approved_at      timestamptz,
  started_at       timestamptz,
  finished_at      timestamptz,
  plan             jsonb       NOT NULL DEFAULT '{}'::jsonb,   -- rows per table before the purge
  deleted          jsonb       NOT NULL DEFAULT '{}'::jsonb,   -- rows deleted per table
  total_deleted    bigint      NOT NULL DEFAULT 0,
  objects_deleted  int,
  identity_status  text,
  keys_destroyed   int,
  certificate      jsonb,
  certificate_sha256 text,
  error            text,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_purge_run_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_purge_run_status_ck CHECK (status IN ('PLANNED','RUNNING','COMPLETED','FAILED','CANCELLED')),
  CONSTRAINT tenant_purge_run_four_eyes_ck CHECK (approved_by IS NULL OR approved_by <> planned_by),
  CONSTRAINT tenant_purge_run_reason_ck CHECK (length(btrim(reason)) > 0)
);
COMMENT ON TABLE saas.tenant_purge_run IS
  '[P] The tenant purge (P8 steps 3-5, BR-SAAS-019, D9): planned by one operator, approved by another, row counts per '
  'table before and deleted, object storage, identities, keys, and the certificate written to platform_audit_event.';
COMMENT ON COLUMN saas.tenant_purge_run.status IS 'pii:P0 PLANNED | RUNNING | COMPLETED | FAILED | CANCELLED';
COMMENT ON COLUMN saas.tenant_purge_run.reason IS 'pii:P1 ticket / contract reference';
COMMENT ON COLUMN saas.tenant_purge_run.planned_by IS 'pii:P1 operator';
COMMENT ON COLUMN saas.tenant_purge_run.planned_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.approved_by IS 'pii:P1 second operator';
COMMENT ON COLUMN saas.tenant_purge_run.approved_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.finished_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.plan IS 'pii:P0 {table: rows} before the purge (counts only)';
COMMENT ON COLUMN saas.tenant_purge_run.deleted IS 'pii:P0 {table: rows deleted} (counts only)';
COMMENT ON COLUMN saas.tenant_purge_run.total_deleted IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.objects_deleted IS 'pii:P0 object storage keys deleted under the tenant prefix';
COMMENT ON COLUMN saas.tenant_purge_run.identity_status IS 'pii:P0 result of the identity step';
COMMENT ON COLUMN saas.tenant_purge_run.keys_destroyed IS 'pii:P0 subject / tenant keys destroyed (crypto-shred)';
COMMENT ON COLUMN saas.tenant_purge_run.certificate IS 'pii:P0 the purge certificate (counts, times, operators)';
COMMENT ON COLUMN saas.tenant_purge_run.certificate_sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_purge_run.error IS 'pii:P0 technical error';
COMMENT ON COLUMN saas.tenant_purge_run.updated_at IS 'pii:P0';
CREATE UNIQUE INDEX tenant_purge_run_open_uq ON saas.tenant_purge_run (tenant_id)
  WHERE status IN ('PLANNED','RUNNING');
ALTER TABLE saas.tenant_purge_run ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.tenant_purge_run FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.tenant_purge_run FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.tenant_purge_run');
GRANT SELECT, INSERT, UPDATE ON saas.tenant_purge_run TO yhrm_platform;

-- the purge job moves the tenant to PURGED and stamps purged_at; the export link ends with the purge
ALTER TABLE saas.tenant ADD COLUMN retention_days int;
COMMENT ON COLUMN saas.tenant.retention_days IS
  'pii:P0 contract retention after termination in days (NULL = platform default, 90); purge_due_at = terminated_at + it';
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_retention_days_ck CHECK (retention_days IS NULL OR retention_days BETWEEN 0 AND 3650);

-- ---------------------------------------------------------------------------------------------------------------
-- Retention job runs  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.retention_run (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  dry_run       boolean     NOT NULL,
  trigger_type  text        NOT NULL,                     -- SCHEDULED | MANUAL
  requested_by  uuid,
  as_of         date        NOT NULL,
  status        text        NOT NULL DEFAULT 'RUNNING',
  started_at    timestamptz NOT NULL DEFAULT now(),
  finished_at   timestamptz,
  eligible      bigint      NOT NULL DEFAULT 0,
  applied       bigint      NOT NULL DEFAULT 0,
  held          bigint      NOT NULL DEFAULT 0,
  error         text,
  CONSTRAINT retention_run_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT retention_run_trigger_ck CHECK (trigger_type IN ('SCHEDULED','MANUAL')),
  CONSTRAINT retention_run_status_ck CHECK (status IN ('RUNNING','COMPLETED','FAILED'))
);
COMMENT ON TABLE saas.retention_run IS
  '[T] One run of the retention job for a tenant (BR-SAAS-082): dry run (report only) or applied.';
COMMENT ON COLUMN saas.retention_run.dry_run IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run.trigger_type IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run.requested_by IS 'pii:P1 user account or operator (soft)';
COMMENT ON COLUMN saas.retention_run.as_of IS 'pii:P0 business date the cut-offs are computed from';
COMMENT ON COLUMN saas.retention_run.status IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run.finished_at IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run.eligible IS 'pii:P0 records past retention';
COMMENT ON COLUMN saas.retention_run.applied IS 'pii:P0 records purged / anonymised';
COMMENT ON COLUMN saas.retention_run.held IS 'pii:P0 records kept by a legal hold';
COMMENT ON COLUMN saas.retention_run.error IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.retention_run');
CREATE POLICY platform_all ON saas.retention_run FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.retention_run TO yhrm_app_saas;
GRANT SELECT ON saas.retention_run TO yhrm_platform;

CREATE TABLE saas.retention_run_item (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  run_id         uuid        NOT NULL,
  data_category  text        NOT NULL,
  module         text,
  action         text        NOT NULL,
  anchor_event   text        NOT NULL,
  retention_period text      NOT NULL,                    -- ISO-8601
  cutoff         date        NOT NULL,
  outcome        text        NOT NULL,                    -- DRY_RUN | APPLIED | NO_HANDLER | HELD | FAILED
  eligible       bigint      NOT NULL DEFAULT 0,
  applied        bigint      NOT NULL DEFAULT 0,
  held           bigint      NOT NULL DEFAULT 0,
  detail         text,
  CONSTRAINT retention_run_item_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT retention_run_item_run_fk FOREIGN KEY (tenant_id, run_id) REFERENCES saas.retention_run (tenant_id, id),
  CONSTRAINT retention_run_item_outcome_ck CHECK (outcome IN ('DRY_RUN','APPLIED','NO_HANDLER','HELD','FAILED'))
);
COMMENT ON TABLE saas.retention_run_item IS '[T] Outcome of one data category (and handler module) in a retention run.';
COMMENT ON COLUMN saas.retention_run_item.run_id IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.data_category IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.module IS 'pii:P0 handler module; NULL = no handler';
COMMENT ON COLUMN saas.retention_run_item.action IS 'pii:P0 PURGE | ANONYMISE | CRYPTO_SHRED | ARCHIVE';
COMMENT ON COLUMN saas.retention_run_item.anchor_event IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.retention_period IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.cutoff IS 'pii:P0 records anchored before this date are past retention';
COMMENT ON COLUMN saas.retention_run_item.outcome IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.eligible IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.applied IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.held IS 'pii:P0';
COMMENT ON COLUMN saas.retention_run_item.detail IS 'pii:P0 counts / error, never personal data';
CREATE INDEX retention_run_item_run_ix ON saas.retention_run_item (tenant_id, run_id);
CALL sys.enable_tenant_rls('saas.retention_run_item');
CREATE POLICY platform_all ON saas.retention_run_item FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.retention_run_item TO yhrm_app_saas;
GRANT SELECT ON saas.retention_run_item TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Asynchronous report exports and scheduled reports  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.report_schedule (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  name           text        NOT NULL,
  report_code    text        NOT NULL,
  parameters     jsonb       NOT NULL DEFAULT '{}'::jsonb,
  columns        text[]      NOT NULL DEFAULT '{}',
  format         text        NOT NULL DEFAULT 'XLSX',
  lang           text        NOT NULL DEFAULT 'vi',
  frequency      text        NOT NULL,                     -- DAILY | WEEKLY | MONTHLY
  day_of_week    smallint,                                 -- ISO 1..7 (WEEKLY)
  day_of_month   smallint,                                 -- 1..28 (MONTHLY)
  run_time       time        NOT NULL DEFAULT '06:00',     -- Asia/Ho_Chi_Minh
  channel        text        NOT NULL DEFAULT 'IN_APP',    -- IN_APP | EMAIL
  recipients     uuid[]      NOT NULL DEFAULT '{}',        -- core.user_account (soft); the owner always receives
  owner_user     uuid        NOT NULL,                     -- runs as this user (scope + masking)
  active         boolean     NOT NULL DEFAULT true,
  next_run_at    timestamptz,
  last_run_at    timestamptz,
  last_export_id uuid,
  last_status    text,
  created_at     timestamptz NOT NULL DEFAULT now(),
  created_by     uuid,
  updated_at     timestamptz NOT NULL DEFAULT now(),
  updated_by     uuid,
  version        int         NOT NULL DEFAULT 0,
  CONSTRAINT report_schedule_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT report_schedule_format_ck CHECK (format IN ('XLSX','CSV','PDF')),
  CONSTRAINT report_schedule_lang_ck CHECK (lang IN ('vi','en')),
  CONSTRAINT report_schedule_frequency_ck CHECK (
       (frequency = 'DAILY'   AND day_of_week IS NULL AND day_of_month IS NULL)
    OR (frequency = 'WEEKLY'  AND day_of_week BETWEEN 1 AND 7 AND day_of_month IS NULL)
    OR (frequency = 'MONTHLY' AND day_of_month BETWEEN 1 AND 28 AND day_of_week IS NULL)),
  CONSTRAINT report_schedule_channel_ck CHECK (channel IN ('IN_APP','EMAIL')),
  CONSTRAINT report_schedule_name_ck CHECK (length(btrim(name)) > 0)
);
COMMENT ON TABLE saas.report_schedule IS
  '[T] Scheduled reports (BR-SAAS-048): a catalogue report run on a schedule as its owner (scope and masking of the '
  'owner at run time) and delivered to the in-app file list or by e-mail.';
COMMENT ON COLUMN saas.report_schedule.name IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.report_code IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.parameters IS 'pii:P1 report parameters (ids, dates, codes)';
COMMENT ON COLUMN saas.report_schedule.columns IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.format IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.lang IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.frequency IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.day_of_week IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.day_of_month IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.run_time IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.channel IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.recipients IS 'pii:P1 user accounts (soft)';
COMMENT ON COLUMN saas.report_schedule.owner_user IS 'pii:P1 user account (soft)';
COMMENT ON COLUMN saas.report_schedule.active IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.next_run_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.last_run_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.last_export_id IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.last_status IS 'pii:P0';
COMMENT ON COLUMN saas.report_schedule.created_by IS 'pii:P1';
COMMENT ON COLUMN saas.report_schedule.updated_by IS 'pii:P1';
CREATE INDEX report_schedule_due_ix ON saas.report_schedule (next_run_at) WHERE active;
CALL sys.enable_tenant_rls('saas.report_schedule');
CREATE POLICY platform_all ON saas.report_schedule FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.report_schedule');
GRANT SELECT, INSERT, UPDATE ON saas.report_schedule TO yhrm_app_saas;

CREATE TABLE saas.report_export (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  report_code    text        NOT NULL,
  kind           text        NOT NULL,                     -- REPORT | LIST
  parameters     jsonb       NOT NULL DEFAULT '{}'::jsonb,
  columns        text[]      NOT NULL DEFAULT '{}',
  format         text        NOT NULL,
  lang           text        NOT NULL DEFAULT 'vi',
  status         text        NOT NULL DEFAULT 'QUEUED',
  requested_by   uuid        NOT NULL,                     -- runs as this user
  schedule_id    uuid,
  requested_at   timestamptz NOT NULL DEFAULT now(),
  started_at     timestamptz,
  completed_at   timestamptz,
  object_key     text,
  file_name      text,
  media_type     text,
  row_count      int,
  size_bytes     bigint,
  sha256         text,
  expires_at     timestamptz,
  download_count int         NOT NULL DEFAULT 0,
  error_code     text,
  error          text,
  updated_at     timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT report_export_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT report_export_kind_ck CHECK (kind IN ('REPORT','LIST')),
  CONSTRAINT report_export_format_ck CHECK (format IN ('XLSX','CSV','PDF')),
  CONSTRAINT report_export_status_ck CHECK (status IN ('QUEUED','RUNNING','READY','FAILED','EXPIRED'))
);
COMMENT ON TABLE saas.report_export IS
  '[T] Asynchronous report / list exports (BR-SAAS-053): run as the requester in the background, the file kept 7 days '
  '(then EXPIRED and deleted), every export audited (who, report, parameters, rows).';
COMMENT ON COLUMN saas.report_export.report_code IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.kind IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.parameters IS 'pii:P1 report parameters (ids, dates, codes)';
COMMENT ON COLUMN saas.report_export.columns IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.format IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.lang IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.status IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.requested_by IS 'pii:P1 user account (soft)';
COMMENT ON COLUMN saas.report_export.schedule_id IS 'pii:P0 saas.report_schedule when scheduled';
COMMENT ON COLUMN saas.report_export.requested_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.completed_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.object_key IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.file_name IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.media_type IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.row_count IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.size_bytes IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.download_count IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.error_code IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.error IS 'pii:P0';
COMMENT ON COLUMN saas.report_export.updated_at IS 'pii:P0';
CREATE INDEX report_export_user_ix ON saas.report_export (tenant_id, requested_by, requested_at DESC);
CREATE INDEX report_export_expiry_ix ON saas.report_export (expires_at) WHERE status = 'READY';
CALL sys.enable_tenant_rls('saas.report_export');
CREATE POLICY platform_all ON saas.report_export FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.report_export');
GRANT SELECT, INSERT, UPDATE ON saas.report_export TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------------------------
-- Functions over every module schema (SECURITY DEFINER, owner yhrm_owner, BYPASSRLS) — platform role only
-- ---------------------------------------------------------------------------------------------------------------

-- The tenant tables (top-level, with a tenant_id column) of the module schemas, with the export / purge policy and
-- the purge level: a table is deleted before every table it references (level = longest chain of referencing
-- tables below it; leaves are 0, delete in ascending level).
CREATE OR REPLACE FUNCTION saas.tenant_data_tables()
RETURNS TABLE (table_name text, rel regclass, exportable boolean, purgeable boolean, purge_level int,
               has_id boolean, self_referencing boolean)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH RECURSIVE t AS (
    SELECT c.oid AS rel, n.nspname || '.' || c.relname AS name
      FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE n.nspname IN ('saas','core','audit','hr','att','pay','rec')
       AND c.relkind IN ('r','p') AND NOT c.relispartition
       AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'tenant_id'
                     AND NOT a.attisdropped)
  ), fk AS (
    SELECT DISTINCT k.conrelid AS child, k.confrelid AS parent
      FROM pg_constraint k
     WHERE k.contype = 'f' AND k.conparentid = 0 AND k.conrelid <> k.confrelid
       AND k.conrelid IN (SELECT rel FROM t) AND k.confrelid IN (SELECT rel FROM t)
  ), up (rel, depth, path) AS (
    SELECT rel, 0, ARRAY[rel] FROM t
    UNION ALL
    SELECT fk.parent, up.depth + 1, up.path || fk.parent
      FROM up JOIN fk ON fk.child = up.rel
     WHERE NOT fk.parent = ANY (up.path) AND up.depth < 64
  )
  SELECT t.name, t.rel::regclass,
         coalesce(p.exportable, true) AND t.name NOT LIKE '%.outbox_event' AND t.name NOT LIKE '%.inbox_message',
         coalesce(p.purgeable, true) AND t.name NOT LIKE 'audit.%',
         (SELECT max(depth) FROM up WHERE up.rel = t.rel)::int,
         EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = t.rel AND a.attname = 'id' AND NOT a.attisdropped),
         EXISTS (SELECT 1 FROM pg_constraint k WHERE k.contype = 'f' AND k.conrelid = t.rel AND k.confrelid = t.rel)
    FROM t LEFT JOIN saas.tenant_data_policy p ON p.table_name = t.name
   ORDER BY 5, 1
$$;
COMMENT ON FUNCTION saas.tenant_data_tables() IS
  'Tenant tables of every module schema with export / purge policy and FK purge level (BR-SAAS-018/019).';

-- Tables are named as text ('schema.table') and resolved INSIDE the definer functions, only among the tenant tables:
-- the platform role has no USAGE on the module schemas, so it cannot cast a name to regclass itself.
CREATE OR REPLACE FUNCTION saas.tenant_table(p_table text)
RETURNS regclass
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$ SELECT d.rel FROM saas.tenant_data_tables() d WHERE d.table_name = p_table $$;

-- The table's comment (data dictionary of the export).
CREATE OR REPLACE FUNCTION saas.tenant_table_comment(p_table text)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$ SELECT obj_description(saas.tenant_table(p_table), 'pg_class') $$;

-- Columns the export carries: no bytea (ciphertext, blind indexes, staged files), no column classified pii:P3.
CREATE OR REPLACE FUNCTION saas.tenant_export_columns(p_table text)
RETURNS TABLE (column_name text, data_type text, nullable boolean, description text, exported boolean)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT a.attname::text, format_type(a.atttypid, a.atttypmod), NOT a.attnotnull,
         col_description(a.attrelid, a.attnum),
         a.atttypid <> 'bytea'::regtype AND coalesce(col_description(a.attrelid, a.attnum), '') NOT LIKE 'pii:P3%'
    FROM pg_attribute a
   WHERE a.attrelid = saas.tenant_table(p_table) AND a.attnum > 0 AND NOT a.attisdropped
   ORDER BY a.attnum
$$;

-- One page of one tenant's rows of one exportable table, as jsonb, ordered by id (tables without id: all rows).
CREATE OR REPLACE FUNCTION saas.export_tenant_rows(p_tenant uuid, p_table_name text, p_after uuid, p_limit int)
RETURNS SETOF jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_ok    boolean;
  v_id    boolean;
  v_cols  text;
  p_table regclass;
BEGIN
  IF p_tenant IS NULL THEN
    RAISE EXCEPTION 'tenant required' USING ERRCODE = '22004';
  END IF;
  SELECT d.rel, d.exportable, d.has_id INTO p_table, v_ok, v_id
    FROM saas.tenant_data_tables() d WHERE d.table_name = p_table_name;
  IF NOT coalesce(v_ok, false) THEN
    RAISE EXCEPTION 'table % is not part of the tenant export', p_table_name USING ERRCODE = '42501';
  END IF;
  SELECT string_agg(quote_ident(c.column_name), ', ') INTO v_cols
    FROM saas.tenant_export_columns(p_table_name) c WHERE c.exported;
  IF v_id THEN
    RETURN QUERY EXECUTE format(
      'SELECT to_jsonb(x) FROM (SELECT %s FROM %s WHERE tenant_id = $1 AND ($2 IS NULL OR id > $2) ORDER BY id LIMIT $3) x',
      v_cols, p_table) USING p_tenant, p_after, coalesce(p_limit, 2147483647);
  ELSE
    RETURN QUERY EXECUTE format('SELECT to_jsonb(x) FROM (SELECT %s FROM %s WHERE tenant_id = $1) x', v_cols, p_table)
      USING p_tenant;
  END IF;
END $$;

-- Rows of one tenant per table (export manifest, purge plan and the certificate's "0 left" check).
CREATE OR REPLACE FUNCTION saas.tenant_row_counts(p_tenant uuid)
RETURNS TABLE (table_name text, row_count bigint, exportable boolean, purgeable boolean, purge_level int)
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  d record;
BEGIN
  FOR d IN SELECT * FROM saas.tenant_data_tables() LOOP
    table_name := d.table_name;
    exportable := d.exportable;
    purgeable := d.purgeable;
    purge_level := d.purge_level;
    EXECUTE format('SELECT count(*) FROM %s WHERE tenant_id = $1', d.rel) INTO row_count USING p_tenant;
    RETURN NEXT;
  END LOOP;
END $$;

-- One purge batch of one table for one tenant. Refused unless the purge window is open and the tenant may be purged.
CREATE OR REPLACE FUNCTION saas.purge_tenant_rows(p_tenant uuid, p_table text, p_limit int)
RETURNS bigint
LANGUAGE plpgsql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_state text;
  v_due   timestamptz;
  v_d     record;
  v_n     bigint;
BEGIN
  IF p_tenant IS NULL OR p_tenant = sys.global_tenant_id() THEN
    RAISE EXCEPTION 'a tenant is required' USING ERRCODE = '22004';
  END IF;
  IF NOT pg_has_role(current_user, 'yhrm_purger', 'MEMBER') THEN
    RAISE EXCEPTION 'purge window closed: yhrm_purger is not granted to %', current_user USING ERRCODE = '42501';
  END IF;
  SELECT state, purge_due_at INTO v_state, v_due FROM saas.tenant WHERE id = p_tenant FOR SHARE;
  IF v_state IS DISTINCT FROM 'TERMINATED' THEN
    RAISE EXCEPTION 'tenant % is %, only a TERMINATED tenant is purged', p_tenant, coalesce(v_state, 'unknown')
      USING ERRCODE = '55000';
  END IF;
  IF v_due IS NULL OR v_due > now() THEN
    RAISE EXCEPTION 'tenant % is in its retention period until %', p_tenant, v_due USING ERRCODE = '55000';
  END IF;
  IF EXISTS (SELECT 1 FROM saas.legal_hold h WHERE h.tenant_id = p_tenant AND h.scope = 'TENANT'
               AND h.released_at IS NULL) THEN
    RAISE EXCEPTION 'tenant % is under a legal hold', p_tenant USING ERRCODE = '55000';
  END IF;
  SELECT * INTO v_d FROM saas.tenant_data_tables() d WHERE d.table_name = p_table;
  IF NOT coalesce(v_d.purgeable, false) THEN
    RAISE EXCEPTION 'table % is not purged with the tenant', p_table USING ERRCODE = '42501';
  END IF;
  PERFORM set_config('app.purge_tenant_id', p_tenant::text, true);
  PERFORM set_config('app.audit_mode', 'BATCH', true);
  IF v_d.has_id AND NOT v_d.self_referencing AND p_limit IS NOT NULL THEN
    EXECUTE format('DELETE FROM %1$s WHERE tenant_id = $1 AND id IN '
                   '(SELECT id FROM %1$s WHERE tenant_id = $1 LIMIT $2)', v_d.rel) USING p_tenant, p_limit;
  ELSE
    EXECUTE format('DELETE FROM %s WHERE tenant_id = $1', v_d.rel) USING p_tenant;
  END IF;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  PERFORM set_config('app.purge_tenant_id', '', true);
  PERFORM set_config('app.audit_mode', '', true);
  RETURN v_n;
END $$;
COMMENT ON FUNCTION saas.purge_tenant_rows(uuid, text, int) IS
  'D9 tenant purge, one batch of one table (DESIGN §3.7): only with yhrm_purger granted to the owner, a TERMINATED '
  'tenant past purge_due_at, no TENANT legal hold; DELETE ... WHERE tenant_id = p_tenant only.';

-- Whether the purge window is open (for the console; never opens it).
CREATE OR REPLACE FUNCTION saas.purge_window_open()
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$ SELECT pg_has_role(current_user, 'yhrm_purger', 'MEMBER') $$;

REVOKE ALL ON FUNCTION saas.tenant_data_tables(), saas.tenant_table(text), saas.tenant_table_comment(text),
  saas.tenant_export_columns(text), saas.export_tenant_rows(uuid, text, uuid, int), saas.tenant_row_counts(uuid),
  saas.purge_tenant_rows(uuid, text, int), saas.purge_window_open() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.tenant_data_tables(), saas.tenant_table_comment(text),
  saas.tenant_export_columns(text), saas.export_tenant_rows(uuid, text, uuid, int), saas.tenant_row_counts(uuid),
  saas.purge_tenant_rows(uuid, text, int), saas.purge_window_open() TO yhrm_platform;
