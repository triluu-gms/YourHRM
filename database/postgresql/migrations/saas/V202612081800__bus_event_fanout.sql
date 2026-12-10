-- saas: Phase-1 event bus (ADR-0004 rev. 2), fan-out of platform-wide events. A global event (outbox row of the
-- sentinel tenant, e.g. saas.LegalParameterPackPublished) is about every tenant, but most consumers work on one
-- tenant's data under RLS: for a consumer declared EACH_TENANT the relay enqueues one bus.Deliver job PER LIVE TENANT
-- (TRIAL, ACTIVE, SUSPENDED: a suspended tenant's payroll must still be right when it comes back), each a pointer to
-- the same event, and the delivery worker runs the consumer in that tenant's context. Idempotency stays
-- consumer:event_id per tenant, ordering consumer:aggregate_id per tenant.
-- SECURITY DEFINER like saas.enqueue_event_delivery (the relay role reads no tenant list); it refuses to fan out an
-- event that is not a global row of the given outbox.
SET lock_timeout = '3s';

CREATE OR REPLACE FUNCTION saas.enqueue_event_fanout(
    p_source_cluster text, p_source_schema text, p_event_id uuid, p_event_created_at timestamptz,
    p_event_type text, p_aggregate_id uuid, p_consumers text[])
RETURNS int
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
DECLARE
  v_tenant uuid;
  v_n int;
BEGIN
  IF p_source_schema IS NULL OR p_source_schema !~ '^[a-z]{2,16}$'
     OR to_regclass(format('%I.outbox_event', p_source_schema)) IS NULL THEN
    RAISE EXCEPTION 'not an outbox schema: %', p_source_schema USING ERRCODE = '22023';
  END IF;
  EXECUTE format('SELECT tenant_id FROM %I.outbox_event WHERE id = $1 AND created_at = $2 AND event_type = $3',
                 p_source_schema)
     INTO v_tenant USING p_event_id, p_event_created_at, p_event_type;
  IF v_tenant IS DISTINCT FROM sys.global_tenant_id() THEN
    RAISE EXCEPTION 'event % is not a global event of %.outbox_event', p_event_id, p_source_schema
      USING ERRCODE = '22023';
  END IF;
  WITH ins AS (
    INSERT INTO saas.job (tenant_id, queue, job_type, priority, payload, idempotency_key, ordering_key)
    SELECT t.id, 'events', 'bus.Deliver', 5,
           jsonb_build_object('source_cluster', p_source_cluster, 'source_schema', p_source_schema,
                              'event_id', p_event_id, 'event_created_at', p_event_created_at,
                              'event_type', p_event_type, 'consumer', c, 'fanout', true),
           c || ':' || p_event_id::text,
           c || ':' || p_aggregate_id::text
      FROM saas.tenant t CROSS JOIN unnest(p_consumers) AS c
     WHERE t.state IN ('TRIAL', 'ACTIVE', 'SUSPENDED') AND t.id <> sys.global_tenant_id()
    ON CONFLICT (tenant_id, job_type, idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING
    RETURNING 1)
  SELECT count(*)::int INTO v_n FROM ins;
  RETURN v_n;
END $$;
REVOKE EXECUTE ON FUNCTION saas.enqueue_event_fanout(text, text, uuid, timestamptz, text, uuid, text[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.enqueue_event_fanout(text, text, uuid, timestamptz, text, uuid, text[]) TO yhrm_relay;
COMMENT ON FUNCTION saas.enqueue_event_fanout(text, text, uuid, timestamptz, text, uuid, text[]) IS
  'Bus relay: one bus.Deliver job per live tenant (TRIAL/ACTIVE/SUSPENDED) and EACH_TENANT consumer for a global event.';
