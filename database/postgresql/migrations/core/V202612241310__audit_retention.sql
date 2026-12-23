-- core (audit): configurable audit retention per category with legal floors (BR-CORE-094, Dev4 core-p2).
-- Audit events are never deleted row by row (audit.tg_audit_guard, D9): they leave only when a whole monthly partition
-- is past the retention of every category of every tenant in it. The purge job (sealer task) computes the plan in Java
-- (tenant periods, legal floors from the Legal Parameter Service) and calls audit.purge_partition, which re-checks the
-- plan against the partition's content, logs one row per tenant (counts, sequence range, the chain boundary hash so
-- verification continues after the purged prefix) and only then detaches and drops the partition.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- Retention category of an audit event: SECURITY (BR-CORE-091 events, role / grant / user changes, support access),
-- PAYROLL_ACCOUNTING (anything of the payroll module) and GENERAL (the rest).
CREATE OR REPLACE FUNCTION audit.event_category(p_schema text, p_type text)
RETURNS text LANGUAGE sql IMMUTABLE AS $$
  SELECT CASE
           WHEN p_type IN ('security', 'role', 'role_permission', 'role_assignment', 'http_request', 'user_account',
                           'support_session') THEN 'SECURITY'
           WHEN p_schema = 'pay' THEN 'PAYROLL_ACCOUNTING'
           ELSE 'GENERAL'
         END
$$;
GRANT EXECUTE ON FUNCTION audit.event_category(text, text) TO yhrm_app_core, yhrm_audit_sealer;

-- The tenant's own period per category, in years; never below the legal floor (checked by Core against the Legal
-- Parameter Service when set, and again by the purge plan). No row = the floor.
CREATE TABLE IF NOT EXISTS audit.retention_setting (
  tenant_id        uuid        NOT NULL,
  category         text        NOT NULL,
  retention_years  int         NOT NULL,
  floor_years      int,                                     -- floor in force when set (pack value, for the record)
  floor_pack_version bigint,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT retention_setting_pk PRIMARY KEY (tenant_id, category),
  CONSTRAINT retention_setting_category_ck CHECK (category IN ('SECURITY','PAYROLL_ACCOUNTING','GENERAL')),
  CONSTRAINT retention_setting_years_ck CHECK (retention_years BETWEEN 1 AND 100),
  CONSTRAINT retention_setting_floor_ck CHECK (floor_years IS NULL OR retention_years >= floor_years)
);
COMMENT ON TABLE audit.retention_setting IS '[P2] BR-CORE-094: tenant audit retention per category (>= legal floor).';
CALL sys.enable_tenant_rls('audit.retention_setting');
DROP POLICY IF EXISTS sealer_read ON audit.retention_setting;
CREATE POLICY sealer_read ON audit.retention_setting FOR SELECT TO yhrm_audit_sealer USING (true);
GRANT SELECT, INSERT, UPDATE ON audit.retention_setting TO yhrm_app_core;
GRANT SELECT ON audit.retention_setting TO yhrm_audit_sealer;
CALL audit.attach_row_audit('audit.retention_setting');

-- One row per tenant per purged partition (append-only, written by audit.purge_partition only).
CREATE TABLE IF NOT EXISTS audit.retention_purge_log (
  tenant_id        uuid        NOT NULL,
  id               uuid        NOT NULL DEFAULT sys.uuid_v7(),
  partition_name   text        NOT NULL,
  period_from      timestamptz NOT NULL,
  period_to        timestamptz NOT NULL,
  event_count      bigint      NOT NULL,
  min_seq          bigint,
  max_seq          bigint,
  boundary_hash    bytea,                                   -- row_hash of max_seq: verification restarts after it
  categories       jsonb       NOT NULL,                    -- {category: {events, years}}
  purged_at        timestamptz NOT NULL DEFAULT now(),
  purged_by        text        NOT NULL DEFAULT session_user,
  CONSTRAINT retention_purge_log_pk PRIMARY KEY (tenant_id, id)
);
CREATE INDEX IF NOT EXISTS retention_purge_log_seq_ix ON audit.retention_purge_log (tenant_id, max_seq DESC);
COMMENT ON TABLE audit.retention_purge_log IS
  '[P2] BR-CORE-094: audit events purged after retention, per tenant and partition, with the chain boundary.';
CALL sys.enable_tenant_rls('audit.retention_purge_log');
DROP POLICY IF EXISTS sealer_read ON audit.retention_purge_log;
CREATE POLICY sealer_read ON audit.retention_purge_log FOR SELECT TO yhrm_audit_sealer USING (true);
GRANT SELECT ON audit.retention_purge_log TO yhrm_app_core, yhrm_audit_sealer;
DROP TRIGGER IF EXISTS trg_retention_purge_log_append_only ON audit.retention_purge_log;
CREATE TRIGGER trg_retention_purge_log_append_only BEFORE UPDATE OR DELETE ON audit.retention_purge_log
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();

-- Purges one monthly partition of audit.audit_event after retention.
-- p_plan = {"tenants": {"<tenant uuid>": {"SECURITY": 2, "PAYROLL_ACCOUNTING": 10, "GENERAL": 5}}} (years in force).
-- Refused when: the name is not a partition of audit.audit_event; a row is unsealed; a (tenant, category) present in
-- the partition has no period in the plan; or the partition's end + that period is after today.
CREATE OR REPLACE FUNCTION audit.purge_partition(p_partition text, p_plan jsonb)
RETURNS bigint
-- row_security = off: the owner (yhrm_owner, BYPASSRLS) reads every tenant; were it ever owned by a role subject to
-- RLS, the reads fail instead of silently seeing no rows (which would make the plan check pass vacuously).
LANGUAGE plpgsql SECURITY DEFINER SET search_path = audit, sys, public, pg_temp SET row_security = off
AS $$
DECLARE
  v_rel regclass;
  v_bound text;
  v_from timestamptz;
  v_to timestamptz;
  v_total bigint := 0;
  r record;
  v_years int;
BEGIN
  SELECT c.oid::regclass, pg_get_expr(c.relpartbound, c.oid) INTO v_rel, v_bound
    FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid JOIN pg_namespace n ON n.oid = c.relnamespace
   WHERE i.inhparent = 'audit.audit_event'::regclass AND n.nspname = 'audit' AND c.relname = p_partition;
  IF v_rel IS NULL THEN
    RAISE EXCEPTION 'audit.% is not a partition of audit.audit_event', p_partition USING ERRCODE = '22023';
  END IF;
  v_from := substring(v_bound FROM $r$FROM \('([^']+)'\)$r$)::timestamptz;
  v_to   := substring(v_bound FROM $r$TO \('([^']+)'\)$r$)::timestamptz;
  IF v_from IS NULL OR v_to IS NULL THEN
    RAISE EXCEPTION 'partition % has no range bound (%)', p_partition, v_bound USING ERRCODE = '22023';
  END IF;

  IF EXISTS (SELECT 1 FROM audit.audit_event e
              WHERE e.occurred_at >= v_from AND e.occurred_at < v_to AND e.sealed_at IS NULL) THEN
    RAISE EXCEPTION 'partition % has unsealed audit events', p_partition USING ERRCODE = '55000';
  END IF;

  FOR r IN SELECT e.tenant_id, audit.event_category(e.object_schema, e.object_type) AS category, count(*) AS n
             FROM audit.audit_event e
            WHERE e.occurred_at >= v_from AND e.occurred_at < v_to
            GROUP BY 1, 2
  LOOP
    v_years := (p_plan -> 'tenants' -> r.tenant_id::text ->> r.category)::int;
    IF v_years IS NULL THEN
      RAISE EXCEPTION 'no retention period for tenant % category % in the plan', r.tenant_id, r.category
        USING ERRCODE = '55000';
    END IF;
    IF (v_to + make_interval(years => v_years))::date > current_date THEN
      RAISE EXCEPTION 'partition % is still retained for tenant % category % (% years)', p_partition, r.tenant_id,
        r.category, v_years USING ERRCODE = '55000';
    END IF;
  END LOOP;

  INSERT INTO audit.retention_purge_log (tenant_id, partition_name, period_from, period_to, event_count, min_seq,
                                         max_seq, boundary_hash, categories)
  SELECT s.tenant_id, p_partition, v_from, v_to, s.n, s.min_seq, s.max_seq,
         (SELECT b.row_hash FROM audit.audit_event b
           WHERE b.tenant_id = s.tenant_id AND b.chain_seq = s.max_seq
             AND b.occurred_at >= v_from AND b.occurred_at < v_to),
         s.categories
    FROM (SELECT e.tenant_id, count(*) AS n, min(e.chain_seq) AS min_seq, max(e.chain_seq) AS max_seq,
                 (SELECT jsonb_object_agg(c.category, jsonb_build_object('events', c.n,
                           'years', (p_plan -> 'tenants' -> e.tenant_id::text ->> c.category)::int))
                    FROM (SELECT audit.event_category(x.object_schema, x.object_type) AS category, count(*) AS n
                            FROM audit.audit_event x
                           WHERE x.tenant_id = e.tenant_id AND x.occurred_at >= v_from AND x.occurred_at < v_to
                           GROUP BY 1) c) AS categories
            FROM audit.audit_event e
           WHERE e.occurred_at >= v_from AND e.occurred_at < v_to
           GROUP BY e.tenant_id) s;
  SELECT coalesce(sum(event_count), 0) INTO v_total FROM audit.retention_purge_log
   WHERE partition_name = p_partition AND period_from = v_from;
  EXECUTE format('ALTER TABLE audit.audit_event DETACH PARTITION %s', v_rel);
  EXECUTE format('DROP TABLE %s', v_rel);
  RETURN v_total;
END $$;
REVOKE EXECUTE ON FUNCTION audit.purge_partition(text, jsonb) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit.purge_partition(text, jsonb) TO yhrm_audit_sealer;
COMMENT ON FUNCTION audit.purge_partition(text, jsonb) IS
  'Dev4 core-p2 BR-CORE-094: drops one audit.audit_event partition after retention, logging what left (never row DELETE).';
