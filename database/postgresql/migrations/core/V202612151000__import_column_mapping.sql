-- core: unknown columns of an opening-balance file are mapped during validation (BR-SAAS-071, US-SAAS-062, R3-09).
-- Custom fields are Phase 2 (BR-CORE-086), so a tenant-specific column of a go-live file must be mapped, during the
-- check of the file, to a standard field of the template or to an attached document; the mapping is part of the
-- validation report and an unmapped column blocks the sign-off and the commit of the job.
-- [{"index": 7, "header": "Size áo", "target": null | "FIELD:<column key>" | "DOCUMENT", "mappedBy": uuid, "mappedAt": ts}]
-- Headers only, never cell values.
SET lock_timeout = '3s';

ALTER TABLE core.import_job ADD COLUMN column_mapping jsonb;
COMMENT ON COLUMN core.import_job.column_mapping IS
  'pii:P1 headers of the file the template does not know and their mapping (FIELD:<key> | DOCUMENT); no cell values';
