-- saas: columns left out of the full tenant export by design (SAAS-P2C-01/02, BR-SAAS-018).
--   * every *_bidx column (blind index / hash under a platform key) is never exported, whatever its type: text hashes
--     of credentials (saas.api_client.secret_bidx, saas.api_access_token.token_bidx) were exported until now;
--   * saas.export_tenant_rows takes the columns a module declares excluded (TenantExportContributor#excludedColumns,
--     TenantExportExclusions: SUBJECT_SECRET, SECURITY_SECRET, TRANSIENT_STAGING) and leaves them out too, so a secret
--     in a text column never reaches the archive;
--   * a bytea column named *_hash (audit chain prev_hash / row_hash, chain heads and anchors) is integrity evidence,
--     not a secret: exported as an ordinary column (hex text, '\x...'), so the audit log stays verifiable;
--   * saas.tenant_export.excluded_columns keeps the list with the reasons ([{"column","reason"}]); they do not make the
--     export incomplete (complete = no omitted column).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.tenant_export ADD COLUMN excluded_columns jsonb;
ALTER TABLE saas.tenant_export ADD CONSTRAINT tenant_export_excluded_ck
  CHECK (excluded_columns IS NULL OR jsonb_typeof(excluded_columns) = 'array');
COMMENT ON COLUMN saas.tenant_export.excluded_columns IS
  'pii:P0 [{"column": "schema.table.column", "reason": "BLIND_INDEX|SUBJECT_SECRET|SECURITY_SECRET|TRANSIENT_STAGING"}]: left out by design, not counted as omitted (SAAS-P2C-02)';

-- Columns the export carries: no bytea (ciphertext, blind indexes, staged files) except *_hash integrity hashes, no
-- column classified pii:P3, no *_bidx column of any type.
CREATE OR REPLACE FUNCTION saas.tenant_export_columns(p_table text)
RETURNS TABLE (column_name text, data_type text, nullable boolean, description text, exported boolean)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT a.attname::text, format_type(a.atttypid, a.atttypmod), NOT a.attnotnull,
         col_description(a.attrelid, a.attnum),
         (a.atttypid <> 'bytea'::regtype OR right(a.attname::text, 5) = '_hash')
           AND coalesce(col_description(a.attrelid, a.attnum), '') NOT LIKE 'pii:P3%'
           AND right(a.attname::text, 5) <> '_bidx'
    FROM pg_attribute a
   WHERE a.attrelid = saas.tenant_table(p_table) AND a.attnum > 0 AND NOT a.attisdropped
   ORDER BY a.attnum
$$;

-- One page of one tenant's rows of one exportable table, as jsonb, ordered by id (tables without id: all rows),
-- without the columns in p_excluded (declared secrets, SAAS-P2C-02).
CREATE OR REPLACE FUNCTION saas.export_tenant_rows(p_tenant uuid, p_table_name text, p_after uuid, p_limit int,
                                                   p_excluded text[])
RETURNS SETOF jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_ok    boolean;
  v_id    boolean;
  v_cols  text;
  p_table regclass;
BEGIN
  IF p_tenant IS NULL THEN
    RAISE EXCEPTION 'tenant required' USING ERRCODE = '22004';
  END IF;
  SELECT d.rel, d.exportable, d.has_id INTO p_table, v_ok, v_id
    FROM saas.tenant_data_tables() d WHERE d.table_name = p_table_name;
  IF NOT coalesce(v_ok, false) THEN
    RAISE EXCEPTION 'table % is not part of the tenant export', p_table_name USING ERRCODE = '42501';
  END IF;
  SELECT string_agg(quote_ident(c.column_name), ', ') INTO v_cols
    FROM saas.tenant_export_columns(p_table_name) c
   WHERE c.exported AND NOT (c.column_name = ANY (coalesce(p_excluded, '{}')));
  IF v_cols IS NULL THEN
    v_cols := 'NULL::int AS "_"';  -- every column left out: rows still counted, carrying nothing
  END IF;
  IF v_id THEN
    RETURN QUERY EXECUTE format(
      'SELECT to_jsonb(x) - ''_'' FROM (SELECT %s FROM %s WHERE tenant_id = $1 AND ($2 IS NULL OR id > $2) ORDER BY id LIMIT $3) x',
      v_cols, p_table) USING p_tenant, p_after, coalesce(p_limit, 2147483647);
  ELSE
    RETURN QUERY EXECUTE format('SELECT to_jsonb(x) - ''_'' FROM (SELECT %s FROM %s WHERE tenant_id = $1) x',
      v_cols, p_table) USING p_tenant;
  END IF;
END $$;

CREATE OR REPLACE FUNCTION saas.export_tenant_rows(p_tenant uuid, p_table_name text, p_after uuid, p_limit int)
RETURNS SETOF jsonb
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$ SELECT saas.export_tenant_rows(p_tenant, p_table_name, p_after, p_limit, '{}'::text[]) $$;

REVOKE ALL ON FUNCTION saas.export_tenant_rows(uuid, text, uuid, int, text[]) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.export_tenant_rows(uuid, text, uuid, int, text[]) TO yhrm_platform;
