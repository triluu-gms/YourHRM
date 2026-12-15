-- saas: feature flags and kill-switches (BR-SAAS-009, Phase 2; replaces the P1 configuration toggles of US-SAAS-072,
-- R2-19, which keep working as the defaults of a flag that has no row here).
--
--   * feature_flag [G]        : one flag, written by operators only (PLATFORM_OPS) on the platform pool. Scopes: global
--                               (enabled_globally), plan (plans = plan codes), release ring (rings, US-SAAS-072),
--                               announced date (effective_from, NFR-SAAS-015), percentage rollout (rollout_percent,
--                               stable bucket of tenant id x flag key) and the kill-switch (killed: off everywhere,
--                               whatever else says). Every change is in the platform audit chain; instances evict their
--                               cache through the cache-invalidation bus and expire it after at most 30 s, so a change
--                               takes effect in <= 60 s without a deployment.
--   * feature_flag_target [T] : a tenant-scoped rule set by an operator: on / off for the whole tenant, or on for the
--                               user groups named (Core role codes, soft; BR-SAAS-009 "nhóm người dùng").
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.feature_flag (
  flag_key          text        NOT NULL,
  module            text        NOT NULL,
  description_vi    text        NOT NULL,
  description_en    text        NOT NULL,
  enabled_globally  boolean     NOT NULL DEFAULT false,
  rings             text[]      NOT NULL DEFAULT '{}',
  plans             text[]      NOT NULL DEFAULT '{}',
  effective_from    date,
  opt_in            boolean     NOT NULL DEFAULT false,
  rollout_percent   smallint    NOT NULL DEFAULT 0,
  killed            boolean     NOT NULL DEFAULT false,
  kill_reason       text,
  killed_at         timestamptz,
  killed_by         uuid,                                        -- operator id
  status            text        NOT NULL DEFAULT 'ACTIVE',
  version           int         NOT NULL DEFAULT 1,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,                                        -- operator id
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,                                        -- operator id
  CONSTRAINT feature_flag_pk PRIMARY KEY (flag_key),
  CONSTRAINT feature_flag_key_ck CHECK (flag_key ~ '^[a-z]+(\.[a-z0-9_]+)+$'),
  CONSTRAINT feature_flag_module_ck CHECK (module IN ('saas','core','hr','ppl','att','pay','rec')),
  CONSTRAINT feature_flag_rings_ck CHECK (rings <@ ARRAY['PILOT','EARLY','GENERAL']::text[]),
  CONSTRAINT feature_flag_percent_ck CHECK (rollout_percent BETWEEN 0 AND 100),
  CONSTRAINT feature_flag_kill_ck CHECK (NOT killed OR (kill_reason IS NOT NULL AND killed_at IS NOT NULL)),
  CONSTRAINT feature_flag_status_ck CHECK (status IN ('ACTIVE','ARCHIVED'))
);
COMMENT ON TABLE saas.feature_flag IS
  '[G] Feature flag / kill-switch (BR-SAAS-009); a configured toggle (US-SAAS-072) without a row keeps its config.';
COMMENT ON COLUMN saas.feature_flag.flag_key IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.module IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.description_vi IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.description_en IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.enabled_globally IS 'pii:P0 on for every tenant';
COMMENT ON COLUMN saas.feature_flag.rings IS 'pii:P0 release rings it is on for';
COMMENT ON COLUMN saas.feature_flag.plans IS 'pii:P0 plan codes it is on for';
COMMENT ON COLUMN saas.feature_flag.effective_from IS 'pii:P0 announced date from which it is on for everyone';
COMMENT ON COLUMN saas.feature_flag.opt_in IS 'pii:P0 tenants may opt in early';
COMMENT ON COLUMN saas.feature_flag.rollout_percent IS 'pii:P0 share of tenants (stable bucket) it is on for';
COMMENT ON COLUMN saas.feature_flag.killed IS 'pii:P0 kill-switch: off everywhere';
COMMENT ON COLUMN saas.feature_flag.kill_reason IS 'pii:P1';
COMMENT ON COLUMN saas.feature_flag.killed_at IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.killed_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.feature_flag.status IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.version IS 'pii:P0 optimistic lock, +1 per change';
COMMENT ON COLUMN saas.feature_flag.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.created_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.feature_flag.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag.updated_by IS 'pii:P1 operator id';

CREATE TABLE saas.feature_flag_target (
  tenant_id    uuid        NOT NULL,
  id           uuid        NOT NULL DEFAULT sys.uuid_v7(),
  flag_key     text        NOT NULL,
  enabled      boolean     NOT NULL,
  user_groups  text[]      NOT NULL DEFAULT '{}',
  reason       text        NOT NULL,
  updated_at   timestamptz NOT NULL DEFAULT now(),
  updated_by   uuid,                                             -- operator id
  CONSTRAINT feature_flag_target_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT feature_flag_target_uq UNIQUE (tenant_id, flag_key),
  CONSTRAINT feature_flag_target_key_ck CHECK (flag_key ~ '^[a-z]+(\.[a-z0-9_]+)+$'),
  CONSTRAINT feature_flag_target_groups_ck CHECK (enabled OR cardinality(user_groups) = 0),
  CONSTRAINT feature_flag_target_reason_ck CHECK (length(btrim(reason)) > 0)
);
COMMENT ON TABLE saas.feature_flag_target IS
  '[T] Tenant (and user-group) rule of a feature flag set by an operator (BR-SAAS-009); no row = flag defaults.';
COMMENT ON COLUMN saas.feature_flag_target.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag_target.id IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag_target.flag_key IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag_target.enabled IS 'pii:P0 on (false = forced off for the tenant)';
COMMENT ON COLUMN saas.feature_flag_target.user_groups IS 'pii:P0 Core role codes; empty = the whole tenant';
COMMENT ON COLUMN saas.feature_flag_target.reason IS 'pii:P1';
COMMENT ON COLUMN saas.feature_flag_target.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.feature_flag_target.updated_by IS 'pii:P1 operator id';

CALL sys.enable_tenant_rls('saas.feature_flag_target'::regclass);
CREATE POLICY platform_all ON saas.feature_flag_target FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

GRANT SELECT ON saas.feature_flag, saas.feature_flag_target TO yhrm_app_saas;
GRANT SELECT, INSERT, UPDATE ON saas.feature_flag TO yhrm_platform;
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.feature_flag_target TO yhrm_platform;
