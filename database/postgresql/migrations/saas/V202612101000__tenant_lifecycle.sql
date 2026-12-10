-- saas: tenant lifecycle and provisioning (EP-SAAS-01; BR-SAAS-001/002/003/007/025, US-SAAS-001..007).
--   * saas.tenant: the suspension mode (BR-SAAS-001 Suspended-ReadOnly / Suspended-Locked; DDL keeps one SUSPENDED
--     state, ADR-0011 §6 SUSPENDED_LOCKED) and the owner identity (US-SAAS-002: a locked tenant lets only its owner in).
--   * saas.tenant_state_transition: every transition with actor, reason and time (append-only).
--   * saas.billing_party (+ legal-entity links): the invoice buyer per tenant (BR-SAAS-002; Core owns the LE master).
--   * saas.tenant_settings: language, time zone, formats, currency, fiscal year, week start (BR-SAAS-025).
--   * saas.provisioning_run: the assisted-provisioning saga with its steps (BR-SAAS-003, US-SAAS-004).
--   * saas.owner_activation: the owner's single-use activation link (US-SAAS-005; credentials stay in Keycloak).
--   * saas.subscription_item: committed seats per module and no overlapping item per module (US-SAAS-007).
--   * saas.suspension_allowlist + saas.claim_jobs: jobs of a suspended / terminating tenant are not claimed, except
--     allow-listed job and event types (ADR-0011 §6, US-SAAS-002).
SET lock_timeout = '3s';

-- ---------------------------------------------------------------------------------------------------------------
-- Tenant: suspension mode + owner
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE saas.tenant ADD COLUMN suspension_mode text;
ALTER TABLE saas.tenant ADD COLUMN owner_identity_id uuid;
ALTER TABLE saas.tenant ADD COLUMN state_changed_at timestamptz;
COMMENT ON COLUMN saas.tenant.suspension_mode IS
  'pii:P0 READ_ONLY | LOCKED while state = SUSPENDED (BR-SAAS-001 Suspended-ReadOnly / Suspended-Locked), else NULL';
COMMENT ON COLUMN saas.tenant.owner_identity_id IS
  'pii:P1 Keycloak user id of the Tenant Owner invited at provisioning (soft ref); the only login of a LOCKED tenant';
COMMENT ON COLUMN saas.tenant.state_changed_at IS 'pii:P0 time of the last state transition';
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_suspension_mode_ck
  CHECK (suspension_mode IN ('READ_ONLY', 'LOCKED')
         AND (state = 'SUSPENDED') = (suspension_mode IS NOT NULL)) NOT VALID;
UPDATE saas.tenant SET suspension_mode = 'LOCKED' WHERE state = 'SUSPENDED' AND suspension_mode IS NULL;
ALTER TABLE saas.tenant VALIDATE CONSTRAINT tenant_suspension_mode_ck;

-- ---------------------------------------------------------------------------------------------------------------
-- State history  [P, append-only]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_state_transition (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  from_state    text,                                       -- NULL = the tenant row was created
  from_mode     text,
  to_state      text        NOT NULL,
  to_mode       text,
  reason        text        NOT NULL,
  actor_type    text        NOT NULL,
  actor_id      uuid,
  occurred_at   timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT tenant_state_transition_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_state_transition_actor_ck CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
  CONSTRAINT tenant_state_transition_reason_ck CHECK (length(btrim(reason)) > 0)
);
COMMENT ON TABLE saas.tenant_state_transition IS
  '[P] Every tenant state transition with actor, reason and time (BR-SAAS-001). Append-only.';
COMMENT ON COLUMN saas.tenant_state_transition.from_state IS 'pii:P0 previous state; NULL when the tenant was created';
COMMENT ON COLUMN saas.tenant_state_transition.from_mode IS 'pii:P0 previous suspension mode';
COMMENT ON COLUMN saas.tenant_state_transition.to_state IS 'pii:P0 new state';
COMMENT ON COLUMN saas.tenant_state_transition.to_mode IS 'pii:P0 new suspension mode';
COMMENT ON COLUMN saas.tenant_state_transition.reason IS 'pii:P1 operator reason (no personal data expected)';
COMMENT ON COLUMN saas.tenant_state_transition.actor_type IS 'pii:P0 OPERATOR | SYSTEM';
COMMENT ON COLUMN saas.tenant_state_transition.actor_id IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.tenant_state_transition.occurred_at IS 'pii:P0';
CREATE TRIGGER trg_append_only BEFORE UPDATE OR DELETE ON saas.tenant_state_transition
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();
ALTER TABLE saas.tenant_state_transition ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.tenant_state_transition FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.tenant_state_transition FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.tenant_state_transition TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Billing party  [T, written by the operator back-office]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.billing_party (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  buyer_tax_code     text        NOT NULL,                  -- MST of the buyer (an organisation)
  buyer_name         text        NOT NULL,
  buyer_address      text        NOT NULL,
  einvoice_email     text,                                  -- where the e-invoice is sent
  einvoice_receiver  text,                                  -- name of the receiving person / department
  is_active          boolean     NOT NULL DEFAULT true,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT billing_party_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT billing_party_tax_code_ck CHECK (buyer_tax_code ~ '^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$')
);
COMMENT ON TABLE saas.billing_party IS
  '[T] Invoice buyer of a tenant (BR-SAAS-002, US-SAAS-003). Core owns the legal-entity master; this is only who '
  'the vendor invoices. Linked to Core legal entities by saas.billing_party_legal_entity (soft refs).';
COMMENT ON COLUMN saas.billing_party.buyer_tax_code IS 'pii:P0 MST of the buying organisation (10 / 10-3 / 12 digits)';
COMMENT ON COLUMN saas.billing_party.buyer_name IS 'pii:P0 legal name of the buyer';
COMMENT ON COLUMN saas.billing_party.buyer_address IS 'pii:P0 registered address of the buyer';
COMMENT ON COLUMN saas.billing_party.einvoice_email IS 'pii:P2 e-mail that receives the e-invoice (may name a person)';
COMMENT ON COLUMN saas.billing_party.einvoice_receiver IS 'pii:P2 name of the person / department receiving invoices';
COMMENT ON COLUMN saas.billing_party.is_active IS 'pii:P0';
CREATE UNIQUE INDEX billing_party_tax_code_uq ON saas.billing_party (tenant_id, buyer_tax_code) WHERE is_active;
CALL sys.enable_tenant_rls('saas.billing_party');
CREATE POLICY platform_all ON saas.billing_party FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.billing_party');

-- Which Core legal entities a billing party pays for: each legal entity is billed to at most one party.
CREATE TABLE saas.billing_party_legal_entity (
  tenant_id         uuid        NOT NULL,
  id                uuid        NOT NULL DEFAULT sys.uuid_v7(),
  billing_party_id  uuid        NOT NULL,
  legal_entity_id   uuid        NOT NULL,                   -- -> core.legal_entity (soft)
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  CONSTRAINT billing_party_legal_entity_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT billing_party_legal_entity_uq UNIQUE (tenant_id, legal_entity_id),
  CONSTRAINT billing_party_legal_entity_party_fk FOREIGN KEY (tenant_id, billing_party_id)
    REFERENCES saas.billing_party (tenant_id, id)
);
COMMENT ON TABLE saas.billing_party_legal_entity IS '[T] Legal entity (Core, soft ref) -> billing party.';
COMMENT ON COLUMN saas.billing_party_legal_entity.billing_party_id IS 'pii:P0';
COMMENT ON COLUMN saas.billing_party_legal_entity.legal_entity_id IS 'pii:P0 core.legal_entity.id (soft)';
CREATE INDEX billing_party_legal_entity_party_ix ON saas.billing_party_legal_entity (tenant_id, billing_party_id);
CALL sys.enable_tenant_rls('saas.billing_party_legal_entity');
CREATE POLICY platform_all ON saas.billing_party_legal_entity FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

GRANT SELECT, INSERT, UPDATE ON saas.billing_party TO yhrm_platform;
GRANT SELECT, INSERT, DELETE ON saas.billing_party_legal_entity TO yhrm_platform;
GRANT SELECT ON saas.billing_party, saas.billing_party_legal_entity TO yhrm_app_saas;

-- ---------------------------------------------------------------------------------------------------------------
-- Tenant settings  [T]  (BR-SAAS-025). The logo stays with Core's company group profile (document service).
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.tenant_settings (
  tenant_id               uuid        NOT NULL,
  id                      uuid        NOT NULL DEFAULT sys.uuid_v7(),
  default_locale          text        NOT NULL DEFAULT 'vi-VN',
  time_zone               text        NOT NULL DEFAULT 'Asia/Ho_Chi_Minh',
  date_format             text        NOT NULL DEFAULT 'dd/MM/yyyy',
  number_format           text        NOT NULL DEFAULT 'DOT_COMMA',  -- grouping '.', decimal ','  (1.234,5)
  currency_code           sys.currency_code NOT NULL DEFAULT 'VND',
  fiscal_year_start_month smallint    NOT NULL DEFAULT 1,
  week_start_day          smallint    NOT NULL DEFAULT 1,            -- ISO: 1 = Monday .. 7 = Sunday
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int         NOT NULL DEFAULT 0,
  CONSTRAINT tenant_settings_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_settings_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT tenant_settings_locale_ck CHECK (default_locale IN ('vi-VN', 'en-US')),
  CONSTRAINT tenant_settings_date_format_ck CHECK (date_format IN ('dd/MM/yyyy', 'yyyy-MM-dd', 'MM/dd/yyyy')),
  CONSTRAINT tenant_settings_number_format_ck CHECK (number_format IN ('DOT_COMMA', 'COMMA_DOT', 'SPACE_COMMA')),
  CONSTRAINT tenant_settings_fy_ck CHECK (fiscal_year_start_month BETWEEN 1 AND 12),
  CONSTRAINT tenant_settings_week_ck CHECK (week_start_day BETWEEN 1 AND 7)
);
COMMENT ON TABLE saas.tenant_settings IS
  '[T] Display defaults of a tenant (BR-SAAS-025, US-SAAS-006). Users override the language on their own account '
  '(core.user_account.locale). Row-audited (core location migration).';
COMMENT ON COLUMN saas.tenant_settings.default_locale IS 'pii:P0 vi-VN | en-US';
COMMENT ON COLUMN saas.tenant_settings.time_zone IS 'pii:P0 IANA zone, default Asia/Ho_Chi_Minh';
COMMENT ON COLUMN saas.tenant_settings.date_format IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_settings.number_format IS 'pii:P0 DOT_COMMA (1.234,5) | COMMA_DOT (1,234.5) | SPACE_COMMA';
COMMENT ON COLUMN saas.tenant_settings.currency_code IS 'pii:P0 display / contract currency, default VND';
COMMENT ON COLUMN saas.tenant_settings.fiscal_year_start_month IS 'pii:P0 1..12';
COMMENT ON COLUMN saas.tenant_settings.week_start_day IS 'pii:P0 ISO day 1 (Monday) .. 7 (Sunday)';
CALL sys.enable_tenant_rls('saas.tenant_settings');
CREATE POLICY platform_all ON saas.tenant_settings FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.tenant_settings');
GRANT SELECT, INSERT, UPDATE ON saas.tenant_settings TO yhrm_app_saas, yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Provisioning saga  [P]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.provisioning_run (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  status        text        NOT NULL DEFAULT 'RUNNING',
  request       jsonb       NOT NULL,                       -- the wizard input (owner contact is P2, nothing P3)
  steps         jsonb       NOT NULL DEFAULT '[]'::jsonb,   -- [{step, status, startedAt, finishedAt, ref, error}]
  error         text,
  started_by    uuid        NOT NULL,
  started_at    timestamptz NOT NULL DEFAULT now(),
  finished_at   timestamptz,
  duration_ms   bigint,
  CONSTRAINT provisioning_run_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT provisioning_run_status_ck CHECK (status IN ('RUNNING', 'SUCCEEDED', 'ROLLED_BACK', 'ROLLBACK_FAILED'))
);
COMMENT ON TABLE saas.provisioning_run IS
  '[P] Assisted provisioning of one tenant (BR-SAAS-003, US-SAAS-004): the steps, their progress and the automatic '
  'rollback. Platform-only.';
COMMENT ON COLUMN saas.provisioning_run.status IS 'pii:P0';
COMMENT ON COLUMN saas.provisioning_run.request IS 'pii:P2 the wizard input incl. the owner''s name and e-mail';
COMMENT ON COLUMN saas.provisioning_run.steps IS 'pii:P0 step progress, ids of created objects, error class';
COMMENT ON COLUMN saas.provisioning_run.error IS 'pii:P1 failure summary';
COMMENT ON COLUMN saas.provisioning_run.started_by IS 'pii:P1 platform operator id';
CREATE INDEX provisioning_run_started_ix ON saas.provisioning_run (started_at DESC);
ALTER TABLE saas.provisioning_run ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.provisioning_run FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.provisioning_run FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.provisioning_run TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Owner activation  [P]  (US-SAAS-005). Keycloak sends the single-use action link and holds the password and MFA
-- factor; this row tracks issue, expiry, resend and the owner's confirmation.
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.owner_activation (
  tenant_id     uuid        NOT NULL,
  id            uuid        NOT NULL DEFAULT sys.uuid_v7(),
  identity_id   uuid        NOT NULL,                       -- Keycloak user id of the owner
  email         text        NOT NULL,
  status        text        NOT NULL DEFAULT 'PENDING',
  expires_at    timestamptz NOT NULL,
  sent_at       timestamptz NOT NULL DEFAULT now(),
  sent_by       uuid,
  activated_at  timestamptz,
  CONSTRAINT owner_activation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT owner_activation_status_ck CHECK (status IN ('PENDING', 'ACTIVATED', 'SUPERSEDED')),
  CONSTRAINT owner_activation_done_ck CHECK ((status = 'ACTIVATED') = (activated_at IS NOT NULL))
);
COMMENT ON TABLE saas.owner_activation IS '[P] Activation links of the Tenant Owner (US-SAAS-005): one PENDING at a time.';
COMMENT ON COLUMN saas.owner_activation.identity_id IS 'pii:P1 Keycloak user id (soft ref)';
COMMENT ON COLUMN saas.owner_activation.email IS 'pii:P2 owner e-mail the link went to';
COMMENT ON COLUMN saas.owner_activation.status IS 'pii:P0 PENDING | ACTIVATED | SUPERSEDED (a resend replaces the link)';
COMMENT ON COLUMN saas.owner_activation.expires_at IS 'pii:P0 default sent_at + 72 h';
COMMENT ON COLUMN saas.owner_activation.sent_by IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.owner_activation.activated_at IS 'pii:P0';
CREATE UNIQUE INDEX owner_activation_pending_uq ON saas.owner_activation (tenant_id) WHERE status = 'PENDING';
ALTER TABLE saas.owner_activation ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.owner_activation FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.owner_activation FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.owner_activation TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Module subscription items (US-SAAS-007)
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE saas.subscription_item ADD COLUMN committed_seats int;
ALTER TABLE saas.subscription_item ADD COLUMN created_by uuid;
COMMENT ON COLUMN saas.subscription_item.committed_seats IS 'pii:P0 committed seats of this module (NULL = the subscription''s)';
COMMENT ON COLUMN saas.subscription_item.created_by IS 'pii:P1 platform operator id';
ALTER TABLE saas.subscription_item ADD CONSTRAINT subscription_item_seats_ck
  CHECK (committed_seats IS NULL OR committed_seats >= 0) NOT VALID;
ALTER TABLE saas.subscription_item VALIDATE CONSTRAINT subscription_item_seats_ck;
ALTER TABLE saas.subscription_item ADD CONSTRAINT subscription_item_period_ck
  CHECK (end_date IS NULL OR end_date >= start_date) NOT VALID;
ALTER TABLE saas.subscription_item VALIDATE CONSTRAINT subscription_item_period_ck;
-- one item per module and subscription at a time (end_date is the last day included)
ALTER TABLE saas.subscription_item ADD CONSTRAINT subscription_item_period_ex EXCLUDE USING gist (
  tenant_id WITH =, subscription_id WITH =, item_code WITH =, daterange(start_date, end_date, '[]') WITH &&);
GRANT UPDATE ON saas.subscription_item TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------------------------
-- Suspension: jobs of a SUSPENDED / TERMINATING tenant are paused except the allow-list (ADR-0011 §6)  [G]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.suspension_allowlist (
  kind     text NOT NULL,                                   -- JOB_TYPE | EVENT_TYPE (bus.Deliver of that event)
  code     text NOT NULL,
  reason   text NOT NULL,
  CONSTRAINT suspension_allowlist_pk PRIMARY KEY (kind, code),
  CONSTRAINT suspension_allowlist_kind_ck CHECK (kind IN ('JOB_TYPE', 'EVENT_TYPE'))
);
COMMENT ON TABLE saas.suspension_allowlist IS
  '[G] Job types / bus events that still run for a suspended tenant (US-SAAS-002 allow-list: own payslip and PIT '
  'certificate, owner export, DSR). Shipped by migrations; operators and tenants never edit it.';
INSERT INTO saas.suspension_allowlist (kind, code, reason) VALUES
  ('EVENT_TYPE', 'saas.TenantStateChanged', 'modules must learn of the suspension and of the reactivation'),
  ('EVENT_TYPE', 'saas.DataSubjectRequestOpened', 'DSR is never blocked (BR-SAAS-017, ADR-0011 §6)'),
  ('EVENT_TYPE', 'saas.ConsentChanged', 'a consent withdrawal is a data-subject right');
GRANT SELECT ON saas.suspension_allowlist TO yhrm_app_saas, yhrm_platform;

CREATE OR REPLACE FUNCTION saas.claim_jobs(p_queue text, p_worker text, p_limit int DEFAULT 1, p_tenant_cap int DEFAULT 2)
RETURNS SETOF saas.job
LANGUAGE sql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  WITH paused AS (                              -- ADR-0011 §6: suspended / terminating tenants
    SELECT t.id FROM saas.tenant t WHERE t.state IN ('SUSPENDED', 'TERMINATING')),
  running AS (
    SELECT tenant_id, count(*) AS n FROM saas.job
     WHERE queue = p_queue AND state = 'RUNNING' GROUP BY tenant_id),
  ranked AS (                                   -- rank READY jobs inside each tenant
    SELECT j.tenant_id, j.id, j.priority,
           coalesce(r.n, 0) AS running_n,
           row_number() OVER (PARTITION BY j.tenant_id ORDER BY j.priority, j.id) AS rn
      FROM saas.job j LEFT JOIN running r ON r.tenant_id = j.tenant_id
     WHERE j.queue = p_queue AND j.state = 'READY' AND j.not_before <= now()
       AND (j.tenant_id NOT IN (SELECT id FROM paused) OR EXISTS (
             SELECT 1 FROM saas.suspension_allowlist a
              WHERE (a.kind = 'JOB_TYPE' AND a.code = j.job_type)
                 OR (a.kind = 'EVENT_TYPE' AND j.job_type = 'bus.Deliver' AND a.code = j.payload ->> 'event_type')))
       AND (j.ordering_key IS NULL OR NOT EXISTS (     -- ordered lane: an older non-terminal job goes first
             SELECT 1 FROM saas.job o
              WHERE o.tenant_id = j.tenant_id AND o.ordering_key = j.ordering_key
                AND o.id < j.id AND o.state IN ('READY','RUNNING','FAILED','PAUSED')))),
  eligible AS (                                 -- respect the per-tenant cap within this batch too
    SELECT tenant_id, id FROM ranked
     WHERE running_n + rn <= p_tenant_cap
     ORDER BY running_n + rn, priority, id      -- fair share: least-served tenants first
     LIMIT p_limit * 4),
  locked AS (
    SELECT j.tenant_id, j.id
      FROM saas.job j JOIN eligible e ON e.tenant_id = j.tenant_id AND e.id = j.id
     WHERE j.state = 'READY'
     LIMIT p_limit
     FOR UPDATE OF j SKIP LOCKED)
  UPDATE saas.job j
     SET state = 'RUNNING', attempts = j.attempts + 1, worker_id = p_worker, heartbeat_at = now()
    FROM locked c
   WHERE j.tenant_id = c.tenant_id AND j.id = c.id
  RETURNING j.*;
$$;
REVOKE EXECUTE ON FUNCTION saas.claim_jobs(text, text, int, int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.claim_jobs(text, text, int, int) TO yhrm_app_saas;
COMMENT ON FUNCTION saas.claim_jobs(text, text, int, int) IS
  'Fair-share claim across tenants (ADR-0011); READY jobs of SUSPENDED / TERMINATING tenants wait unless their job '
  'type or bus event type is in saas.suspension_allowlist (§6). They run once the tenant is reactivated.';
