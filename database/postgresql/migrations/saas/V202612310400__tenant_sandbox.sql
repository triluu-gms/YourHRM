-- saas: tenant sandbox (BR-SAAS-031, Phase 2).
--   A Tenant Admin requests a sandbox: a separate tenant (saas.tenant.is_sandbox, source_tenant_id) that copies the
--   tenant's rows of the module schemas (core, hr, att, pay, rec) to try configuration, imports and training. It has
--   no subscription, so it is never billed, and it expires (then it is terminated and purged like any tenant).
--   What is copied (saas.sandbox_copy_plan):
--     * every tenant table of the module schemas except outbox / inbox; rows keep their ids (keys are
--       (tenant_id, id), so the copy is consistent with the new tenant_id);
--     * never ciphertext: the sandbox has its own keys, the source's ciphertext could not be read there. Nullable
--       bytea columns are copied as NULL; a table with a NOT NULL bytea column (bank accounts, identity documents,
--       import rows, bank payment lines) is skipped, and so is every table that references a skipped one;
--     * with mask_pii (default): text columns classified pii:P1..P3 become 'SBX-' + 8 hex characters of their hash,
--       other P1..P3 columns become NULL when nullable. A column that a CHECK or a foreign key constrains (a code from
--       a closed list, a pair of columns set together, a reference) is kept as it is, so the copy stays valid; NOT
--       NULL non-text columns (e.g. a date of birth) are kept as well. Masking makes the copy pseudonymous, not
--       anonymous (D-dev2-18). Columns of hr / rec named like a personal name, an e-mail, a phone or an address are
--       masked too even without a pii comment (hr.person.family_name / given_name have none), as a safety net.
--   Audit, the saas schema (billing, keys, jobs) and documents are never copied.
SET lock_timeout = '3s';
SET statement_timeout = '120s';

CREATE TABLE saas.tenant_sandbox (
  tenant_id          uuid        NOT NULL,                -- the source (production) tenant
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  sandbox_tenant_id  uuid,                                -- saas.tenant of the sandbox, once created
  status             text        NOT NULL DEFAULT 'REQUESTED',
  mask_pii           boolean     NOT NULL DEFAULT true,
  reason             text,
  requested_by       uuid,                                -- core.user_account (soft)
  requested_by_operator uuid,
  requested_at       timestamptz NOT NULL DEFAULT now(),
  started_at         timestamptz,
  completed_at       timestamptz,
  expires_at         timestamptz,
  attempts           int         NOT NULL DEFAULT 0,
  copied             jsonb,                               -- table -> rows
  skipped            jsonb,                               -- table -> why
  error              text,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT tenant_sandbox_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_sandbox_status_ck CHECK (status IN ('REQUESTED','PROVISIONING','READY','FAILED','EXPIRED'))
);
COMMENT ON TABLE saas.tenant_sandbox IS
  '[T] Sandbox tenants requested by a tenant (BR-SAAS-031): copy of the module data, optional masking, not billed, expires.';
COMMENT ON COLUMN saas.tenant_sandbox.sandbox_tenant_id IS 'pii:P0 saas.tenant of the sandbox (is_sandbox = true)';
COMMENT ON COLUMN saas.tenant_sandbox.status IS 'pii:P0 REQUESTED | PROVISIONING | READY | FAILED | EXPIRED';
COMMENT ON COLUMN saas.tenant_sandbox.mask_pii IS 'pii:P0 personal data replaced by placeholders in the copy';
COMMENT ON COLUMN saas.tenant_sandbox.reason IS 'pii:P1';
COMMENT ON COLUMN saas.tenant_sandbox.requested_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.tenant_sandbox.requested_by_operator IS 'pii:P1 platform operator';
COMMENT ON COLUMN saas.tenant_sandbox.requested_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_sandbox.started_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_sandbox.completed_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_sandbox.expires_at IS 'pii:P0 end of the sandbox (then terminated and purged)';
COMMENT ON COLUMN saas.tenant_sandbox.attempts IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_sandbox.copied IS 'pii:P0 rows copied per table';
COMMENT ON COLUMN saas.tenant_sandbox.skipped IS 'pii:P0 tables not copied and why';
COMMENT ON COLUMN saas.tenant_sandbox.error IS 'pii:P0 technical error (no data)';
COMMENT ON COLUMN saas.tenant_sandbox.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_sandbox.version IS 'pii:P0';
CREATE UNIQUE INDEX tenant_sandbox_open_uq ON saas.tenant_sandbox (tenant_id)
  WHERE status IN ('REQUESTED','PROVISIONING','READY');
CREATE INDEX tenant_sandbox_queue_ix ON saas.tenant_sandbox (status, requested_at) WHERE status IN ('REQUESTED','PROVISIONING');
CALL sys.enable_tenant_rls('saas.tenant_sandbox');
CREATE POLICY platform_all ON saas.tenant_sandbox FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
CALL sys.attach_touch_trigger('saas.tenant_sandbox');
GRANT SELECT, INSERT, UPDATE ON saas.tenant_sandbox TO yhrm_app_saas, yhrm_platform;

INSERT INTO saas.tenant_data_policy (table_name, exportable, purgeable, reason) VALUES
  ('saas.tenant_sandbox', true, true, 'Sandbox requests of the tenant (BR-SAAS-031)')
ON CONFLICT (table_name) DO NOTHING;

-- The copy plan: module tables in parent-first order, and which are skipped (and why).
CREATE OR REPLACE FUNCTION saas.sandbox_copy_plan()
RETURNS TABLE (table_name text, copy_level int, copyable boolean, skip_reason text)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH RECURSIVE m AS (
    SELECT d.table_name, d.rel, d.purge_level
      FROM saas.tenant_data_tables() d
     WHERE split_part(d.table_name, '.', 1) IN ('core','hr','att','pay','rec')
       AND d.table_name NOT LIKE '%.outbox_event' AND d.table_name NOT LIKE '%.inbox_message'
  ), secret AS (
    SELECT m.rel, 'NOT NULL ciphertext column ' || min(a.attname) AS why
      FROM m JOIN pg_attribute a ON a.attrelid = m.rel
     WHERE a.atttypid = 'bytea'::regtype AND a.attnotnull AND NOT a.attisdropped AND a.attnum > 0
     GROUP BY m.rel
  ), skipped (rel, why) AS (
    SELECT rel, why FROM secret
    UNION
    SELECT k.conrelid, 'references ' || s.rel::regclass::text
      FROM pg_constraint k JOIN skipped s ON s.rel = k.confrelid
     WHERE k.contype = 'f' AND k.conrelid <> k.confrelid AND k.conrelid IN (SELECT rel FROM m)
  )
  SELECT m.table_name, m.purge_level, NOT EXISTS (SELECT 1 FROM skipped s WHERE s.rel = m.rel),
         (SELECT min(s.why) FROM skipped s WHERE s.rel = m.rel)
    FROM m
   ORDER BY m.purge_level DESC, m.table_name
$$;

-- Copies one table's rows of p_source into the sandbox p_target (which must be a sandbox of p_source).
CREATE OR REPLACE FUNCTION saas.copy_tenant_rows(p_source uuid, p_target uuid, p_table text, p_mask boolean)
RETURNS bigint
LANGUAGE plpgsql VOLATILE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_rel   regclass;
  v_ok    boolean;
  v_cols  text;
  v_vals  text;
  v_n     bigint;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM saas.tenant t WHERE t.id = p_target AND t.is_sandbox
                   AND t.source_tenant_id = p_source) THEN
    RAISE EXCEPTION 'tenant % is not a sandbox of %', p_target, p_source USING ERRCODE = '42501';
  END IF;
  SELECT p.copyable INTO v_ok FROM saas.sandbox_copy_plan() p WHERE p.table_name = p_table;
  IF NOT coalesce(v_ok, false) THEN
    RAISE EXCEPTION 'table % is not copied to a sandbox', p_table USING ERRCODE = '42501';
  END IF;
  v_rel := saas.tenant_table(p_table);
  SELECT string_agg(quote_ident(a.attname), ', ' ORDER BY a.attnum),
         string_agg(CASE
           WHEN a.attname = 'tenant_id' THEN '$2'
           WHEN a.atttypid = 'bytea'::regtype THEN 'NULL'
           WHEN p_mask AND (coalesce(col_description(a.attrelid, a.attnum), '') ~ '^pii:P[123]'
                OR (split_part(p_table, '.', 1) IN ('hr', 'rec') AND a.atttypid IN ('text'::regtype, 'varchar'::regtype)
                    AND a.attname ~ '((^|_)(family|middle|given|latin|preferred|full|first|last|display)_name$|email|phone|mobile|address)'))
                AND NOT EXISTS (SELECT 1 FROM pg_constraint k
                                 WHERE k.conrelid = a.attrelid AND k.contype IN ('c', 'f')
                                   AND a.attnum = ANY (k.conkey)) THEN
             CASE WHEN a.atttypid IN ('text'::regtype, 'varchar'::regtype) THEN
                    format('CASE WHEN %1$I IS NULL THEN NULL ELSE ''SBX-'' || substr(md5(%1$I::text), 1, 8) END', a.attname)
                  WHEN NOT a.attnotnull THEN 'NULL'
                  ELSE quote_ident(a.attname) END
           ELSE quote_ident(a.attname) END, ', ' ORDER BY a.attnum)
    INTO v_cols, v_vals
    FROM pg_attribute a
   WHERE a.attrelid = v_rel AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = '';
  EXECUTE format('INSERT INTO %s (%s) SELECT %s FROM %s WHERE tenant_id = $1', v_rel, v_cols, v_vals, v_rel)
    USING p_source, p_target;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_n;
END $$;
COMMENT ON FUNCTION saas.copy_tenant_rows(uuid, uuid, text, boolean) IS
  'BR-SAAS-031: copies one module table of the source tenant into its sandbox (new tenant_id, same ids, no '
  'ciphertext, optional masking of pii:P1..P3). Refuses a target that is not a sandbox of the source.';

REVOKE ALL ON FUNCTION saas.sandbox_copy_plan(), saas.copy_tenant_rows(uuid, uuid, text, boolean) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.sandbox_copy_plan(), saas.copy_tenant_rows(uuid, uuid, text, boolean) TO yhrm_platform;
