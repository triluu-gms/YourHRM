-- core (audit): Phase-1 audit gaps (Dev4 core-p2; BR-CORE-092, US-CORE-092, NFR-CORE-008).
--  1. WORM export of the daily chain anchors: the object-lock retention date and the sha256 of the exported object
--     are kept next to exported_uri (the copy itself lives in SaaS object storage with object lock).
--  2. audit.chain_breaks: every break of a tenant chain (not only the first one, as audit.verify_chain), resynchronising
--     after each break so one tampered row is reported once; usable from a purge boundary (BR-CORE-094) through p_prev.
--  3. audit.chain_verification: the report of each verification run (scheduled job or manual), per tenant.
--  4. audit.maintain_partitions: monthly partitions of audit.audit_event ahead of time (the baseline only created four;
--     no job created more), run by the sealer's daily task.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE audit.chain_anchor
  ADD COLUMN IF NOT EXISTS exported_sha256    text,
  ADD COLUMN IF NOT EXISTS worm_retain_until  date;
COMMENT ON COLUMN audit.chain_anchor.exported_sha256 IS 'sha256 (hex) of the anchor object written to WORM storage';
COMMENT ON COLUMN audit.chain_anchor.worm_retain_until IS 'object-lock retention date of the WORM copy (compliance mode)';

-- Every break in [p_from, p_to]. kind: GAP (missing sequence numbers p_from..to_seq: deleted rows),
-- LINK (prev_hash differs from the previous row's row_hash: a row was removed, inserted or re-hashed),
-- CONTENT (row_hash does not match the row's content: the row was edited). After a break the walk continues from the
-- row's own stored hashes, so each damaged row is reported once. p_prev = row_hash before p_from (NULL: read it from
-- the chain, genesis = empty); a purged prefix passes the boundary hash recorded by the purge.
CREATE OR REPLACE FUNCTION audit.chain_breaks(p_tenant uuid, p_from bigint, p_to bigint, p_prev bytea DEFAULT NULL)
RETURNS TABLE (seq bigint, kind text, to_seq bigint)
LANGUAGE plpgsql STABLE AS $$
DECLARE
  r audit.audit_event;
  v_prev bytea := p_prev;
  v_expected bigint := p_from;
  v_after_gap boolean := false;
BEGIN
  IF v_prev IS NULL THEN
    SELECT e.row_hash INTO v_prev FROM audit.audit_event e WHERE e.tenant_id = p_tenant AND e.chain_seq = p_from - 1;
    v_prev := coalesce(v_prev, '\x'::bytea);
  END IF;
  FOR r IN SELECT * FROM audit.audit_event e
            WHERE e.tenant_id = p_tenant AND e.chain_seq BETWEEN p_from AND p_to ORDER BY e.chain_seq
  LOOP
    IF r.chain_seq > v_expected THEN
      seq := v_expected; kind := 'GAP'; to_seq := r.chain_seq - 1;
      RETURN NEXT;
      v_after_gap := true;
    END IF;
    IF NOT v_after_gap AND r.prev_hash IS DISTINCT FROM v_prev THEN
      seq := r.chain_seq; kind := 'LINK'; to_seq := r.chain_seq;
      RETURN NEXT;
    END IF;
    IF r.row_hash IS DISTINCT FROM digest(coalesce(r.prev_hash, '\x'::bytea)
                                          || convert_to(audit.canonical(r), 'UTF8'), 'sha256') THEN
      seq := r.chain_seq; kind := 'CONTENT'; to_seq := r.chain_seq;
      RETURN NEXT;
    END IF;
    v_prev := r.row_hash;
    v_expected := r.chain_seq + 1;
    v_after_gap := false;
  END LOOP;
  IF v_expected <= p_to THEN
    seq := v_expected; kind := 'GAP'; to_seq := p_to;
    RETURN NEXT;
  END IF;
END $$;
REVOKE EXECUTE ON FUNCTION audit.chain_breaks(uuid, bigint, bigint, bytea) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit.chain_breaks(uuid, bigint, bigint, bytea) TO yhrm_audit_sealer, yhrm_app_core;

CREATE TABLE IF NOT EXISTS audit.chain_verification (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  trigger_type       text        NOT NULL,                 -- SCHEDULED | MANUAL
  mode               text        NOT NULL,                 -- FULL | INCREMENTAL
  started_at         timestamptz NOT NULL DEFAULT now(),
  finished_at        timestamptz,
  from_seq           bigint      NOT NULL,
  to_seq             bigint      NOT NULL,
  last_sealed_seq    bigint      NOT NULL,
  unsealed_count     bigint      NOT NULL DEFAULT 0,
  breaks             jsonb       NOT NULL DEFAULT '[]'::jsonb,   -- [{seq, kind, toSeq}]
  anchors_checked    int         NOT NULL DEFAULT 0,
  anchor_mismatches  jsonb       NOT NULL DEFAULT '[]'::jsonb,   -- [{date, lastSeq, reason}]
  worm_checked       int         NOT NULL DEFAULT 0,
  worm_mismatches    jsonb       NOT NULL DEFAULT '[]'::jsonb,   -- [{date, reason}]
  intact             boolean     NOT NULL,
  requested_by       uuid,                                 -- user of a MANUAL run
  CONSTRAINT chain_verification_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT chain_verification_trigger_ck CHECK (trigger_type IN ('SCHEDULED','MANUAL')),
  CONSTRAINT chain_verification_mode_ck CHECK (mode IN ('FULL','INCREMENTAL'))
);
CREATE INDEX IF NOT EXISTS chain_verification_time_ix ON audit.chain_verification (tenant_id, started_at DESC);
COMMENT ON TABLE audit.chain_verification IS
  '[P1] US-CORE-092: report of each audit chain verification (every break, anchor and WORM mismatches). Append-only.';
CALL sys.enable_tenant_rls('audit.chain_verification');
DROP POLICY IF EXISTS sealer_all ON audit.chain_verification;
CREATE POLICY sealer_all ON audit.chain_verification FOR ALL TO yhrm_audit_sealer USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON audit.chain_verification TO yhrm_app_core, yhrm_audit_sealer;

-- the sealer reads the tenant list of the chain heads for the verification job
GRANT SELECT ON audit.chain_head TO yhrm_audit_sealer;

-- Monthly partitions of audit.audit_event: previous month, current month and N ahead (idempotent).
CREATE OR REPLACE FUNCTION audit.maintain_partitions(p_months_ahead int DEFAULT 3)
RETURNS int
LANGUAGE plpgsql SECURITY DEFINER SET search_path = audit, sys, pg_temp
AS $$
DECLARE
  v_before int;
  v_after int;
BEGIN
  IF p_months_ahead IS NULL OR p_months_ahead < 0 OR p_months_ahead > 12 THEN
    RAISE EXCEPTION 'months ahead must be 0..12';
  END IF;
  SELECT count(*) INTO v_before FROM pg_inherits WHERE inhparent = 'audit.audit_event'::regclass;
  CALL sys.create_range_partitions('audit.audit_event', 'month',
                                   (date_trunc('month', current_date) - interval '1 month')::date, p_months_ahead + 2);
  SELECT count(*) INTO v_after FROM pg_inherits WHERE inhparent = 'audit.audit_event'::regclass;
  RETURN v_after - v_before;
END $$;
REVOKE EXECUTE ON FUNCTION audit.maintain_partitions(int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit.maintain_partitions(int) TO yhrm_audit_sealer;
COMMENT ON FUNCTION audit.maintain_partitions(int) IS
  'Dev4 core-p2: creates the missing monthly partitions of audit.audit_event up to N months ahead (sealer daily task).';
