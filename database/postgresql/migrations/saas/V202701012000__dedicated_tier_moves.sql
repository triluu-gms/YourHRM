-- saas: Dedicated tier and tier moves (BR-SAAS-022, ADR-0036). Every cluster runs the same DDL and code; a dedicated
-- cluster holds one tenant. Moving a tenant between clusters / tiers is an operator procedure with a downtime window
-- of at most 4 h, and it must have been rehearsed:
--   * cluster [P]           : registry of the clusters placements point to (pool / dedicated, VN only, status).
--   * tier_move [P]         : one move or rehearsal of a tenant: PLANNED -> FROZEN (real move: the tenant is read-only)
--                             -> VERIFIED (row counts of every tenant table equal on source and target) -> DONE
--                             (real move: placement switched, tier updated, writes reopened); ROLLED_BACK / CANCELLED
--                             before DONE. A rehearsal never freezes nor switches; a real move needs a DONE rehearsal
--                             of the same tenant and target cluster within 30 days whose copy took <= the window.
--   * saas.tenant.maintenance_mode : READ_ONLY while a move is frozen (TenantStates answers READ_ONLY).
--   * saas.tenant_row_counts(tenant): rows per tenant table of THIS database, for the operator to compare the source
--                             and target clusters (run by ops on both; never by the application roles).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------------ clusters
CREATE TABLE saas.cluster (
  id                  text        NOT NULL,
  kind                text        NOT NULL,
  region              text        NOT NULL DEFAULT 'VN',
  status              text        NOT NULL DEFAULT 'ACTIVE',
  capacity_employees  integer,
  description         text,
  created_at          timestamptz NOT NULL DEFAULT now(),
  created_by          uuid,
  updated_at          timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT cluster_pk PRIMARY KEY (id),
  CONSTRAINT cluster_id_ck CHECK (id ~ '^[a-z0-9][a-z0-9-]{1,62}$'),
  CONSTRAINT cluster_kind_ck CHECK (kind IN ('POOL','DEDICATED')),
  CONSTRAINT cluster_region_ck CHECK (region = 'VN'),
  CONSTRAINT cluster_status_ck CHECK (status IN ('ACTIVE','DRAINING','RETIRED')),
  CONSTRAINT cluster_capacity_ck CHECK (capacity_employees IS NULL OR capacity_employees > 0),
  CONSTRAINT cluster_description_ck CHECK (description IS NULL OR length(description) <= 500)
);
COMMENT ON TABLE saas.cluster IS '[P] Database clusters tenant placements point to (ADR-0036, BR-SAAS-022).';
COMMENT ON COLUMN saas.cluster.id IS 'pii:P0 e.g. pool-hcm-01, ded-acme';
COMMENT ON COLUMN saas.cluster.kind IS 'pii:P0 POOL (shared) | DEDICATED (one tenant)';
COMMENT ON COLUMN saas.cluster.region IS 'pii:P0 VN only (BR-SAAS-024)';
COMMENT ON COLUMN saas.cluster.status IS 'pii:P0 ACTIVE | DRAINING (no new tenants) | RETIRED';
COMMENT ON COLUMN saas.cluster.capacity_employees IS 'pii:P0 sizing hint (~100k per pool cluster)';
COMMENT ON COLUMN saas.cluster.description IS 'pii:P0';
COMMENT ON COLUMN saas.cluster.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.cluster.created_by IS 'pii:P1 platform operator (soft)';
COMMENT ON COLUMN saas.cluster.updated_at IS 'pii:P0';
ALTER TABLE saas.cluster ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.cluster FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.cluster FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.cluster TO yhrm_platform;

-- the clusters placements already point to
INSERT INTO saas.cluster (id, kind, description)
SELECT DISTINCT p.cluster_id, CASE WHEN p.tier = 'DEDICATED' THEN 'DEDICATED' ELSE 'POOL' END,
       'registered from existing placements'
  FROM saas.tenant_placement p
 WHERE p.cluster_id ~ '^[a-z0-9][a-z0-9-]{1,62}$'
ON CONFLICT (id) DO NOTHING;
INSERT INTO saas.cluster (id, kind, description) VALUES ('pool-hcm-01', 'POOL', 'default shared pool')
ON CONFLICT (id) DO NOTHING;

-- ------------------------------------------------------------------------------------------------ maintenance
ALTER TABLE saas.tenant ADD COLUMN maintenance_mode text;
ALTER TABLE saas.tenant ADD CONSTRAINT tenant_maintenance_ck CHECK (maintenance_mode IS NULL OR maintenance_mode = 'READ_ONLY');
COMMENT ON COLUMN saas.tenant.maintenance_mode IS 'pii:P0 READ_ONLY while a tier move is frozen (BR-SAAS-022)';

-- ------------------------------------------------------------------------------------------------ tier moves
CREATE TABLE saas.tier_move (
  id               uuid        NOT NULL DEFAULT sys.uuid_v7(),
  tenant_id        uuid        NOT NULL,
  rehearsal        boolean     NOT NULL,
  from_cluster     text        NOT NULL,
  from_tier        text        NOT NULL,
  to_cluster       text        NOT NULL REFERENCES saas.cluster (id),
  to_tier          text        NOT NULL,
  status           text        NOT NULL DEFAULT 'PLANNED',
  planned_start    timestamptz NOT NULL,
  max_downtime     interval    NOT NULL DEFAULT interval '4 hours',
  reason           text        NOT NULL,
  runbook_ref      text,
  frozen_at        timestamptz,
  copy_started_at  timestamptz,
  copy_finished_at timestamptz,
  verified_at      timestamptz,
  finished_at      timestamptz,
  source_counts    jsonb,
  target_counts    jsonb,
  identity_step    text,
  outcome_note     text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid        NOT NULL,
  updated_by       uuid,
  CONSTRAINT tier_move_pk PRIMARY KEY (id),
  CONSTRAINT tier_move_tier_ck CHECK (from_tier IN ('SHARED','DEDICATED') AND to_tier IN ('SHARED','DEDICATED')),
  CONSTRAINT tier_move_status_ck CHECK (status IN ('PLANNED','FROZEN','VERIFIED','DONE','ROLLED_BACK','CANCELLED')),
  CONSTRAINT tier_move_other_cluster_ck CHECK (from_cluster <> to_cluster),
  CONSTRAINT tier_move_window_ck CHECK (max_downtime > interval '0' AND max_downtime <= interval '4 hours'),
  CONSTRAINT tier_move_rehearsal_ck CHECK (NOT rehearsal OR frozen_at IS NULL),
  CONSTRAINT tier_move_reason_ck CHECK (length(btrim(reason)) BETWEEN 3 AND 500),
  CONSTRAINT tier_move_text_ck CHECK ((runbook_ref IS NULL OR length(runbook_ref) <= 500)
      AND (identity_step IS NULL OR length(identity_step) <= 500)
      AND (outcome_note IS NULL OR length(outcome_note) <= 500)),
  CONSTRAINT tier_move_copy_ck CHECK (copy_finished_at IS NULL OR copy_finished_at >= copy_started_at)
);
CREATE UNIQUE INDEX tier_move_open_uq ON saas.tier_move (tenant_id)
  WHERE status IN ('PLANNED','FROZEN','VERIFIED');
CREATE INDEX tier_move_tenant_ix ON saas.tier_move (tenant_id, created_at DESC);
COMMENT ON TABLE saas.tier_move IS '[P] Moves and rehearsals of a tenant between clusters / tiers (BR-SAAS-022).';
COMMENT ON COLUMN saas.tier_move.id IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.rehearsal IS 'pii:P0 a rehearsal copies and verifies, never freezes nor switches';
COMMENT ON COLUMN saas.tier_move.from_cluster IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.from_tier IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.to_cluster IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.to_tier IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.status IS 'pii:P0 PLANNED | FROZEN | VERIFIED | DONE | ROLLED_BACK | CANCELLED';
COMMENT ON COLUMN saas.tier_move.planned_start IS 'pii:P0 outside the 25th-5th payroll window (ADR-0036)';
COMMENT ON COLUMN saas.tier_move.max_downtime IS 'pii:P0 <= 4 h';
COMMENT ON COLUMN saas.tier_move.reason IS 'pii:P0 why (contract change, sizing)';
COMMENT ON COLUMN saas.tier_move.runbook_ref IS 'pii:P0 change ticket / runbook run';
COMMENT ON COLUMN saas.tier_move.frozen_at IS 'pii:P0 start of the downtime (writes refused)';
COMMENT ON COLUMN saas.tier_move.copy_started_at IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.copy_finished_at IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.verified_at IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.finished_at IS 'pii:P0 end of the downtime';
COMMENT ON COLUMN saas.tier_move.source_counts IS 'pii:P0 rows per tenant table on the source (counts only)';
COMMENT ON COLUMN saas.tier_move.target_counts IS 'pii:P0 rows per tenant table on the target (counts only)';
COMMENT ON COLUMN saas.tier_move.identity_step IS 'pii:P0 how the identity realm was handled (SHARED <-> DEDICATED)';
COMMENT ON COLUMN saas.tier_move.outcome_note IS 'pii:P0 rollback / cancel reason';
COMMENT ON COLUMN saas.tier_move.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.tier_move.created_by IS 'pii:P1 platform operator (soft)';
COMMENT ON COLUMN saas.tier_move.updated_by IS 'pii:P1 platform operator (soft)';
ALTER TABLE saas.tier_move ENABLE ROW LEVEL SECURITY;
ALTER TABLE saas.tier_move FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_all ON saas.tier_move FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.tier_move TO yhrm_platform;

-- Row counts: the operator compares saas.tenant_row_counts(tenant) (V202612310100, one row per tenant table) of the
-- source and the target, e.g. SELECT jsonb_object_agg(table_name, row_count) FROM saas.tenant_row_counts(:tenant).
