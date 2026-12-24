-- core: document archive / purge by retention class, legal hold (BR-CORE-104, Dev4 core-p2).
--  * archived_at: when the daily job moved the document to ARCHIVED (read-only, still downloadable).
--  * retention_due_at is now computed by Core's document retention job from the class's legal parameter
--    (RETENTION.<CLASS>_YEARS [verify-legal]) and the anchor date (unresolved class or unknown anchor = NULL = kept).
--  * index of the documents the purge job looks at.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE core.document ADD COLUMN IF NOT EXISTS archived_at timestamptz;
ALTER TABLE core.document DROP CONSTRAINT IF EXISTS document_archived_ck;
ALTER TABLE core.document ADD CONSTRAINT document_archived_ck CHECK (archived_at IS NULL OR status IN ('ARCHIVED','PURGED'));

CREATE INDEX IF NOT EXISTS document_retention_due_ix ON core.document (tenant_id, retention_due_at)
  WHERE status <> 'PURGED' AND NOT legal_hold AND retention_due_at IS NOT NULL;

COMMENT ON COLUMN core.document.retention_due_at IS
  'BR-CORE-104: computed by Core''s document retention job (class years from LPS + anchor); NULL = kept';
COMMENT ON COLUMN core.document.archived_at IS 'BR-CORE-104: moved to ARCHIVED by the retention job';
