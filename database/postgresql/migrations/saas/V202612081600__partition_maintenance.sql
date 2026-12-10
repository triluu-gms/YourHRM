-- saas: partition maintenance for what the SaaS scheduler owns (DESIGN §10.2: partitions created ahead by the SaaS
-- scheduler, no DEFAULT partition, so a missing one fails the insert loudly). The baseline only created a few
-- periods when the database was built: outbox_event 10 days, inbox_message 3 months, usage_record 4 months.
--
--   * saas.maintain_bus_partitions(): outbox_event (daily) and inbox_message (monthly) of EVERY module schema
--     (the bus infrastructure of ADR-0004 rev. 2 / ADR-0028 is SaaS's; the template is sys.create_outbox_inbox).
--     Creates the days / months ahead, and drops partitions past retention (outbox 7 days, inbox 90 days, DESIGN
--     §9.1). An outbox partition is KEPT while it still holds an unpublished event, or an event that an unfinished
--     bus.Deliver job points to (e.g. a DEAD delivery an operator may replay): retention never loses an event.
--   * saas.maintain_partitions(): saas.usage_record (monthly). Never drops: billing data (hot 25 months, then
--     archived by the retention job, not here).
--   * saas.purge_finished_jobs(): SUCCEEDED / CANCELLED jobs older than N days. DEAD jobs stay until an operator
--     replays or discards them.
--
-- SECURITY DEFINER (owner yhrm_owner owns every module table), fixed table lists, no caller-given names; only the
-- SaaS runtime (yhrm_app_saas) may call them. Concurrent callers serialise on an advisory lock. A partition that
-- cannot be locked within lock_timeout is skipped this run (counted as kept), never waited on.
SET lock_timeout = '3s';

CREATE OR REPLACE FUNCTION saas.partition_bounds(p_part regclass, OUT lower_bound timestamptz, OUT upper_bound timestamptz)
LANGUAGE sql STABLE SET search_path = pg_catalog, pg_temp
AS $$
  SELECT (regexp_match(b, 'FROM \(''([^'']+)''\)'))[1]::timestamptz,
         (regexp_match(b, 'TO \(''([^'']+)''\)'))[1]::timestamptz
    FROM (SELECT pg_get_expr(c.relpartbound, c.oid) AS b FROM pg_class c WHERE c.oid = p_part) x;
$$;
REVOKE EXECUTE ON FUNCTION saas.partition_bounds(regclass) FROM PUBLIC;

CREATE OR REPLACE FUNCTION saas.maintain_bus_partitions(
    p_days_ahead int DEFAULT 7, p_outbox_keep_days int DEFAULT 7, p_inbox_keep_days int DEFAULT 90)
RETURNS TABLE (parent text, created int, dropped int, kept int)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, sys, pg_temp SET lock_timeout = '2s'
AS $$
DECLARE
  s record;
  p record;
  v_parent regclass;
  v_before int;
  v_busy boolean;
  v_kind text;
BEGIN
  IF p_days_ahead IS NULL OR p_days_ahead NOT BETWEEN 1 AND 31 THEN
    RAISE EXCEPTION 'days ahead must be 1..31' USING ERRCODE = '22023';
  END IF;
  IF p_outbox_keep_days IS NULL OR p_outbox_keep_days NOT BETWEEN 1 AND 90 THEN
    RAISE EXCEPTION 'outbox retention must be 1..90 days' USING ERRCODE = '22023';
  END IF;
  IF p_inbox_keep_days IS NULL OR p_inbox_keep_days NOT BETWEEN 30 AND 730 THEN
    RAISE EXCEPTION 'inbox retention must be 30..730 days' USING ERRCODE = '22023';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('saas.maintain_bus_partitions', 0));

  FOR s IN SELECT n.nspname::text AS schema, c.relname::text AS rel
             FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relkind = 'p' AND c.relname IN ('outbox_event', 'inbox_message')
            ORDER BY 1, 2 LOOP
    v_parent := format('%I.%I', s.schema, s.rel)::regclass;
    v_kind := s.rel;
    parent := s.schema || '.' || s.rel;
    created := 0; dropped := 0; kept := 0;

    SELECT count(*) INTO v_before FROM pg_inherits WHERE inhparent = v_parent;
    IF v_kind = 'outbox_event' THEN
      CALL sys.create_range_partitions(v_parent, 'day', current_date - 1, p_days_ahead + 2);
    ELSE
      CALL sys.create_range_partitions(v_parent, 'month', current_date, 3);
    END IF;
    SELECT count(*) - v_before INTO created FROM pg_inherits WHERE inhparent = v_parent;

    FOR p IN SELECT i.inhrelid::regclass AS part, b.lower_bound, b.upper_bound
               FROM pg_inherits i CROSS JOIN LATERAL saas.partition_bounds(i.inhrelid::regclass) b
              WHERE i.inhparent = v_parent
                AND b.upper_bound <= now() - make_interval(days => CASE v_kind WHEN 'outbox_event'
                                                                   THEN p_outbox_keep_days ELSE p_inbox_keep_days END)
              ORDER BY b.lower_bound LOOP
      IF v_kind = 'outbox_event' THEN
        EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s WHERE published_at IS NULL)', p.part) INTO v_busy;
        IF NOT v_busy THEN
          SELECT EXISTS (SELECT 1 FROM saas.job j
                          WHERE j.job_type = 'bus.Deliver' AND j.state NOT IN ('SUCCEEDED', 'CANCELLED')
                            AND j.payload ->> 'source_schema' = s.schema
                            AND (j.payload ->> 'event_created_at')::timestamptz >= p.lower_bound
                            AND (j.payload ->> 'event_created_at')::timestamptz < p.upper_bound)
            INTO v_busy;
        END IF;
        IF v_busy THEN
          kept := kept + 1;
          CONTINUE;
        END IF;
      END IF;
      BEGIN
        EXECUTE format('DROP TABLE %s', p.part);
        dropped := dropped + 1;
      EXCEPTION WHEN lock_not_available THEN
        kept := kept + 1;
      END;
    END LOOP;
    RETURN NEXT;
  END LOOP;
END $$;
REVOKE EXECUTE ON FUNCTION saas.maintain_bus_partitions(int, int, int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.maintain_bus_partitions(int, int, int) TO yhrm_app_saas;
COMMENT ON FUNCTION saas.maintain_bus_partitions(int, int, int) IS
  'Creates the outbox (daily) / inbox (monthly) partitions of every module schema ahead and drops expired ones; an '
  'outbox partition with an unpublished event or an unfinished bus.Deliver job is kept (DESIGN §9.1, §10.2).';

CREATE OR REPLACE FUNCTION saas.maintain_partitions(p_months_ahead int DEFAULT 3)
RETURNS int
LANGUAGE plpgsql SECURITY DEFINER SET search_path = saas, sys, pg_temp SET lock_timeout = '2s'
AS $$
DECLARE
  v_before int;
  v_after int;
BEGIN
  IF p_months_ahead IS NULL OR p_months_ahead NOT BETWEEN 0 AND 12 THEN
    RAISE EXCEPTION 'months ahead must be 0..12' USING ERRCODE = '22023';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('saas.maintain_partitions', 0));
  SELECT count(*) INTO v_before FROM pg_inherits WHERE inhparent = 'saas.usage_record'::regclass;
  CALL sys.create_range_partitions('saas.usage_record', 'month',
                                   (date_trunc('month', current_date) - interval '1 month')::date, p_months_ahead + 2);
  SELECT count(*) INTO v_after FROM pg_inherits WHERE inhparent = 'saas.usage_record'::regclass;
  RETURN v_after - v_before;
END $$;
REVOKE EXECUTE ON FUNCTION saas.maintain_partitions(int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.maintain_partitions(int) TO yhrm_app_saas;
COMMENT ON FUNCTION saas.maintain_partitions(int) IS
  'Creates the missing monthly partitions of saas.usage_record up to N months ahead (nightly SaaS job). Never drops.';

CREATE OR REPLACE FUNCTION saas.purge_finished_jobs(p_keep_days int DEFAULT 30, p_limit int DEFAULT 10000)
RETURNS int
LANGUAGE sql SECURITY DEFINER SET search_path = saas, pg_temp
AS $$
  WITH doomed AS (
    SELECT tenant_id, id FROM saas.job
     WHERE state IN ('SUCCEEDED', 'CANCELLED')
       AND finished_at < now() - make_interval(days => greatest(coalesce(p_keep_days, 30), 7))
     ORDER BY finished_at
     LIMIT least(greatest(coalesce(p_limit, 10000), 1), 100000)
     FOR UPDATE SKIP LOCKED),
  gone AS (
    DELETE FROM saas.job j USING doomed d WHERE j.tenant_id = d.tenant_id AND j.id = d.id RETURNING 1)
  SELECT count(*)::int FROM gone;
$$;
REVOKE EXECUTE ON FUNCTION saas.purge_finished_jobs(int, int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.purge_finished_jobs(int, int) TO yhrm_app_saas;
COMMENT ON FUNCTION saas.purge_finished_jobs(int, int) IS
  'Deletes SUCCEEDED / CANCELLED jobs finished more than N (>= 7) days ago, in batches. DEAD jobs are kept.';

-- For saas.purge_finished_jobs(). A plain build: saas.job is still small before go-live, and CREATE INDEX
-- CONCURRENTLY cannot finish inside the Flyway runner (it waits on the runner's own lock session).
CREATE INDEX IF NOT EXISTS job_finished_ix ON saas.job (finished_at) WHERE state IN ('SUCCEEDED', 'CANCELLED');
