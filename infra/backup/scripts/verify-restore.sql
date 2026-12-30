-- NFR-SAAS-006: checks run against a RESTORED database (restore drill, before any failover is declared good).
-- Run as a superuser of the restored instance: psql -v ON_ERROR_STOP=1 -f verify-restore.sql
-- Prints one line per check: check | ok | detail. The drill fails when any ok = false.
\pset format unaligned
\pset fieldsep '|'
\pset tuples_only on

WITH module_schemas(s) AS (VALUES ('saas'), ('core'), ('audit'), ('hr'), ('att'), ('pay'), ('rec'), ('sys'))
SELECT 'schemas_present', count(*) = 8, string_agg(s, ',') FILTER (WHERE n.nspname IS NULL)
  FROM module_schemas m LEFT JOIN pg_namespace n ON n.nspname = m.s;

-- the migrations of every module location were restored with the data (ADR-0031)
SELECT 'flyway_history_' || n.nspname, true, (xpath('/row/c/text()',
         query_to_xml(format('select count(*) as c from %I.flyway_schema_history where success', n.nspname),
                      false, true, '')))[1]::text || ' migrations'
  FROM pg_namespace n
 WHERE EXISTS (SELECT 1 FROM pg_class c WHERE c.relnamespace = n.oid AND c.relname = 'flyway_schema_history')
 ORDER BY n.nspname;

-- isolation survives a restore: every tenant table still has RLS enabled and forced (BR-SAAS-023)
SELECT 'rls_forced_on_tenant_tables', count(*) = 0, coalesce(string_agg(n.nspname || '.' || c.relname, ','), '')
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname IN ('core', 'hr', 'att', 'pay', 'rec') AND c.relkind IN ('r', 'p') AND NOT c.relispartition
   AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped)
   AND NOT (c.relrowsecurity AND c.relforcerowsecurity);

-- the application roles exist and can log in (secrets are re-applied from the vault after a restore)
SELECT 'app_roles', count(*) >= 6, string_agg(rolname, ',' ORDER BY rolname)
  FROM pg_roles WHERE rolname LIKE 'yhrm\_app\_%' AND rolcanlogin;

-- tenants and their state (the drill report compares these with the source at the recovery target)
SELECT 'tenants', true, coalesce(string_agg(state || '=' || n, ',' ORDER BY state), 'none')
  FROM (SELECT state, count(*) AS n FROM saas.tenant GROUP BY state) t;

-- the latest business write that made it into the restore (RPO evidence: compare with the recovery target time)
SELECT 'latest_audit_event', true, coalesce(max(occurred_at)::text, 'none') FROM audit.audit_event;
SELECT 'latest_outbox_event_core', true, coalesce(max(created_at)::text, 'none') FROM core.outbox_event;

-- no unpublished events lost track of: the relay resumes from published_at IS NULL
SELECT 'unpublished_outbox_core', true, count(*)::text FROM core.outbox_event WHERE published_at IS NULL;

-- the tamper-evident audit chain: every tenant's chain head matches the last sealed event of that tenant
SELECT 'audit_chain_heads', count(*) FILTER (WHERE h.last_seq <> coalesce(e.max_seq, 0)) = 0,
       count(*)::text || ' heads, ' || count(*) FILTER (WHERE h.last_seq <> coalesce(e.max_seq, 0))::text
       || ' out of step'
  FROM audit.chain_head h
  LEFT JOIN (SELECT tenant_id, max(chain_seq) AS max_seq FROM audit.audit_event GROUP BY tenant_id) e
         ON e.tenant_id = h.tenant_id;

-- jobs that were RUNNING at the recovery target are requeued by the scheduler (saas.requeue_stale_jobs)
SELECT 'jobs_running_at_target', true, count(*)::text FROM saas.job WHERE state = 'RUNNING';
