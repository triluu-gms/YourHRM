-- saas: Phase-1 event bus (ADR-0004 rev. 2). A delivery worker that died leaves its claimed jobs RUNNING, which
-- blocks their ordered lane (consumer:aggregate) for good. The worker calls this before claiming: RUNNING jobs whose
-- heartbeat is older than p_stale go back to READY (delivery is at-least-once, consumers dedupe on event id).
-- SECURITY DEFINER like saas.claim_jobs: it works across tenants, so the runtime role never needs BYPASSRLS.
SET lock_timeout = '3s';

CREATE OR REPLACE FUNCTION saas.requeue_stale_jobs(p_queue text, p_stale interval)
RETURNS int
LANGUAGE sql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  WITH stale AS (
    UPDATE saas.job SET state = 'READY', worker_id = NULL,
           last_error = left(coalesce(last_error || ' | ', '') || 'worker lost (heartbeat ' || heartbeat_at || ')', 500)
     WHERE queue = p_queue AND state = 'RUNNING' AND heartbeat_at < now() - p_stale
    RETURNING 1)
  SELECT count(*)::int FROM stale;
$$;
REVOKE EXECUTE ON FUNCTION saas.requeue_stale_jobs(text, interval) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.requeue_stale_jobs(text, interval) TO yhrm_app_saas;
