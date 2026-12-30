-- saas: completeness of the full tenant export (BR-SAAS-018, D-dev2-02). The archive's manifest already lists the
-- columns no module contributor supplied (omittedColumns, complete); the export row now keeps the same facts so the
-- owner and the operator see, without opening the archive, whether the export is complete.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.tenant_export
  ADD COLUMN complete boolean,
  ADD COLUMN omitted_columns text[],
  ADD COLUMN decrypted_columns text[];
COMMENT ON COLUMN saas.tenant_export.complete IS
  'pii:P0 true when no encrypted / pii:P3 column was left out of the archive (NULL until READY)';
COMMENT ON COLUMN saas.tenant_export.omitted_columns IS
  'pii:P0 schema.table.column names left out of the archive: no module TenantExportContributor supplies them';
COMMENT ON COLUMN saas.tenant_export.decrypted_columns IS
  'pii:P0 schema.table.column names written in clear by their module''s TenantExportContributor';
