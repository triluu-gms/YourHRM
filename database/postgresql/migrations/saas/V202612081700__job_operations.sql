-- saas: job operations for the operator back-office (role PLATFORM_OPS). A DEAD job is the "dead-letter topic" of the
-- Phase-1 bus (ADR-0004 rev. 2) and of every other queue: it stays until an operator replays it (back to READY, a
-- fresh attempt budget) or discards it (CANCELLED). Operators have no default access to tenant data (BR-SAAS-033), so
-- they never read saas.job directly (no yhrm_platform policy on it): these SECURITY DEFINER functions return job
-- metadata and, only for bus.Deliver, the pointer payload (schema, event id, type, consumer; never business data).
-- Every replay / discard is written to the platform audit chain under app.operator_id (set by the platform
-- transaction manager), in the same transaction.
SET lock_timeout = '3s';

CREATE OR REPLACE FUNCTION saas.ops_job_summary()
RETURNS TABLE (queue text, job_type text, state text, jobs bigint, oldest timestamptz)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT j.queue, j.job_type, j.state, count(*), min(j.created_at)
    FROM saas.job j
   WHERE j.state IN ('READY', 'RUNNING', 'FAILED', 'PAUSED', 'DEAD')
   GROUP BY j.queue, j.job_type, j.state
   ORDER BY j.queue, j.job_type, j.state;
$$;

CREATE OR REPLACE FUNCTION saas.ops_dead_jobs(p_queue text DEFAULT NULL, p_tenant uuid DEFAULT NULL, p_limit int DEFAULT 50)
RETURNS TABLE (tenant_id uuid, id uuid, queue text, job_type text, attempts int, last_error text,
               created_at timestamptz, finished_at timestamptz, pointer jsonb)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  SELECT j.tenant_id, j.id, j.queue, j.job_type, j.attempts, j.last_error, j.created_at, j.finished_at,
         CASE WHEN j.job_type = 'bus.Deliver'
              THEN jsonb_build_object('source_schema', j.payload -> 'source_schema', 'event_id', j.payload -> 'event_id',
                                      'event_created_at', j.payload -> 'event_created_at',
                                      'event_type', j.payload -> 'event_type', 'consumer', j.payload -> 'consumer')
         END
    FROM saas.job j
   WHERE j.state = 'DEAD'
     AND (p_queue IS NULL OR j.queue = p_queue)
     AND (p_tenant IS NULL OR j.tenant_id = p_tenant)
   ORDER BY j.finished_at DESC NULLS LAST, j.id DESC
   LIMIT least(greatest(coalesce(p_limit, 50), 1), 500);
$$;

CREATE OR REPLACE FUNCTION saas.ops_resolve_dead_job(p_tenant uuid, p_id uuid, p_action text, p_reason text)
RETURNS text
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
DECLARE
  v_operator uuid := nullif(current_setting('app.operator_id', true), '')::uuid;
  v_job saas.job%ROWTYPE;
  v_state text;
BEGIN
  IF v_operator IS NULL THEN
    RAISE EXCEPTION 'a signed-in operator is required' USING ERRCODE = '42501';
  END IF;
  IF p_action IS NULL OR p_action NOT IN ('REPLAY', 'DISCARD') THEN
    RAISE EXCEPTION 'action must be REPLAY or DISCARD' USING ERRCODE = '22023';
  END IF;
  IF coalesce(btrim(p_reason), '') = '' THEN
    RAISE EXCEPTION 'a reason is required' USING ERRCODE = '22023';
  END IF;
  SELECT * INTO v_job FROM saas.job WHERE tenant_id = p_tenant AND id = p_id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN NULL;
  END IF;
  IF v_job.state <> 'DEAD' THEN
    RAISE EXCEPTION 'job is %, not DEAD', v_job.state USING ERRCODE = '55000';
  END IF;
  v_state := CASE p_action WHEN 'REPLAY' THEN 'READY' ELSE 'CANCELLED' END;
  UPDATE saas.job
     SET state = v_state,
         attempts = CASE p_action WHEN 'REPLAY' THEN 0 ELSE attempts END,
         not_before = now(), worker_id = NULL, heartbeat_at = NULL,
         finished_at = CASE p_action WHEN 'REPLAY' THEN NULL ELSE now() END,
         last_error = left(coalesce(last_error || ' | ', '') || lower(p_action) || 'ed by operator', 500)
   WHERE tenant_id = p_tenant AND id = p_id;
  INSERT INTO saas.platform_audit_event (actor_type, actor_id, tenant_id, action, detail)
  VALUES ('OPERATOR', v_operator, p_tenant, CASE p_action WHEN 'REPLAY' THEN 'job.Replayed' ELSE 'job.Discarded' END,
          jsonb_build_object('job_id', p_id, 'queue', v_job.queue, 'job_type', v_job.job_type,
                             'attempts', v_job.attempts, 'reason', left(btrim(p_reason), 500)));
  RETURN v_state;
END $$;

REVOKE EXECUTE ON FUNCTION saas.ops_job_summary(), saas.ops_dead_jobs(text, uuid, int),
       saas.ops_resolve_dead_job(uuid, uuid, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.ops_job_summary(), saas.ops_dead_jobs(text, uuid, int),
      saas.ops_resolve_dead_job(uuid, uuid, text, text) TO yhrm_platform;
COMMENT ON FUNCTION saas.ops_resolve_dead_job(uuid, uuid, text, text) IS
  'Operator back-office: DEAD job -> READY (REPLAY, attempts reset) or CANCELLED (DISCARD), audited in '
  'saas.platform_audit_event under app.operator_id.';
