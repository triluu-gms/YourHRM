-- saas: the sandbox copy reports the personal data it could not mask (BR-SAAS-031, D-dev2-18).
--   Masking is pseudonymisation, not anonymisation: a personal-data column constrained by a CHECK or a foreign key,
--   or a NOT NULL column that is not text (e.g. a date of birth), is copied as it is so that the copy stays valid.
--   saas.sandbox_column_rules(table) is now the single source of the per-column rule; copy_tenant_rows builds its
--   INSERT from it, and the worker stores the personal-data columns kept as they are in tenant_sandbox.unmasked so that
--   the DPO sees the remaining risk. Personal-data column = comment pii:P1..P3, or in hr / rec a text column named like
--   a personal name, an e-mail, a phone or an address (hr.person.family_name / given_name have no pii comment yet).
SET lock_timeout = '3s';
SET statement_timeout = '120s';

ALTER TABLE saas.tenant_sandbox ADD COLUMN unmasked jsonb;
COMMENT ON COLUMN saas.tenant_sandbox.unmasked IS
  'pii:P0 personal-data columns copied unmasked (table.column -> why); null = masking off or not run';

-- One row per copied column: rule COPY | TENANT | DROP_CIPHERTEXT | MASK_TEXT | MASK_NULL | KEEP_CONSTRAINED |
-- KEEP_NOT_NULL (the last two only for personal-data columns when masking).
CREATE OR REPLACE FUNCTION saas.sandbox_column_rules(p_table text, p_mask boolean)
RETURNS TABLE (column_name name, attnum int, personal boolean, rule text)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  WITH c AS (
    SELECT a.attname, a.attnum::int AS attnum, a.atttypid, a.attnotnull,
           (coalesce(col_description(a.attrelid, a.attnum), '') ~ '^pii:P[123]'
            OR (split_part(p_table, '.', 1) IN ('hr', 'rec')
                AND a.atttypid IN ('text'::regtype, 'varchar'::regtype)
                AND a.attname ~ '((^|_)(family|middle|given|latin|preferred|full|first|last|display)_name$|email|phone|mobile|address)'))
             AS personal,
           EXISTS (SELECT 1 FROM pg_constraint k WHERE k.conrelid = a.attrelid AND k.contype IN ('c', 'f')
                     AND a.attnum = ANY (k.conkey)) AS constrained
      FROM pg_attribute a
     WHERE a.attrelid = saas.tenant_table(p_table) AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = ''
  )
  SELECT c.attname, c.attnum, c.personal,
         CASE WHEN c.attname = 'tenant_id' THEN 'TENANT'
              WHEN c.atttypid = 'bytea'::regtype THEN 'DROP_CIPHERTEXT'
              WHEN NOT p_mask OR NOT c.personal THEN 'COPY'
              WHEN c.constrained THEN 'KEEP_CONSTRAINED'
              WHEN c.atttypid IN ('text'::regtype, 'varchar'::regtype) THEN 'MASK_TEXT'
              WHEN NOT c.attnotnull THEN 'MASK_NULL'
              ELSE 'KEEP_NOT_NULL' END
    FROM c
$$;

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
  SELECT string_agg(quote_ident(r.column_name), ', ' ORDER BY r.attnum),
         string_agg(CASE r.rule
           WHEN 'TENANT' THEN '$2'
           WHEN 'DROP_CIPHERTEXT' THEN 'NULL'
           WHEN 'MASK_TEXT' THEN
             format('CASE WHEN %1$I IS NULL THEN NULL ELSE ''SBX-'' || substr(md5(%1$I::text), 1, 8) END', r.column_name)
           WHEN 'MASK_NULL' THEN 'NULL'
           ELSE quote_ident(r.column_name) END, ', ' ORDER BY r.attnum)
    INTO v_cols, v_vals
    FROM saas.sandbox_column_rules(p_table, p_mask) r;
  EXECUTE format('INSERT INTO %s (%s) SELECT %s FROM %s WHERE tenant_id = $1', v_rel, v_cols, v_vals, v_rel)
    USING p_source, p_target;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_n;
END $$;

-- The personal-data columns of the copyable tables that a masked copy keeps as they are, and why.
CREATE OR REPLACE FUNCTION saas.sandbox_unmasked_columns()
RETURNS TABLE (table_name text, column_name text, why text)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT p.table_name, r.column_name::text,
         CASE r.rule WHEN 'KEEP_CONSTRAINED' THEN 'constrained by a CHECK or a foreign key'
                     ELSE 'NOT NULL, not text' END
    FROM saas.sandbox_copy_plan() p
    CROSS JOIN LATERAL saas.sandbox_column_rules(p.table_name, true) r
   WHERE p.copyable AND r.personal AND r.rule IN ('KEEP_CONSTRAINED', 'KEEP_NOT_NULL')
   ORDER BY 1, 2
$$;

REVOKE ALL ON FUNCTION saas.sandbox_column_rules(text, boolean), saas.sandbox_unmasked_columns() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.sandbox_column_rules(text, boolean), saas.sandbox_unmasked_columns() TO yhrm_platform;
