-- Recruitment Phase 2 round 2 (Dev4, D-rec-dev4-03): the candidate uploads the scans of pre-boarding items through
-- the portal (Core Documents.trustedUpload, type REC_CANDIDATE_SENSITIVE, validated and antivirus-scanned).
--
-- rec.preboarding_item_type: per-item upload limits (scan_max_files, scan_max_bytes, scan_media_types). Scans only
--   (C-02): PDF, JPEG or PNG; at most 10 files and 10 MB a file (the Core document type's own limit).
-- rec.preboarding_item_document: the scans of an item, each one a rec.candidate_file (owner rec.candidate) so that
--   access control, download audit and anonymisation of candidate files apply to them. removed_at ends a scan's
--   place in the item's set (e.g. a fresh set after HR rejected the item); the file itself is kept until retention.
--   rec.preboarding_item.document_id stays the latest scan (HR's verification checks it).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.preboarding_item_type
  ADD COLUMN scan_max_files   int    NOT NULL DEFAULT 3,
  ADD COLUMN scan_max_bytes   bigint NOT NULL DEFAULT 5242880,
  ADD COLUMN scan_media_types text[] NOT NULL DEFAULT ARRAY['application/pdf','image/jpeg','image/png'];
ALTER TABLE rec.preboarding_item_type
  ADD CONSTRAINT preboarding_item_type_scan_files_ck CHECK (scan_max_files BETWEEN 1 AND 10),
  ADD CONSTRAINT preboarding_item_type_scan_bytes_ck CHECK (scan_max_bytes BETWEEN 1024 AND 10485760),
  ADD CONSTRAINT preboarding_item_type_scan_media_ck CHECK (cardinality(scan_media_types) >= 1
      AND scan_media_types <@ ARRAY['application/pdf','image/jpeg','image/png']);
COMMENT ON COLUMN rec.preboarding_item_type.scan_max_files IS 'pii:P0 most scans the candidate may upload for the item';
COMMENT ON COLUMN rec.preboarding_item_type.scan_max_bytes IS 'pii:P0 largest scan file in bytes';
COMMENT ON COLUMN rec.preboarding_item_type.scan_media_types IS 'pii:P0 accepted media types of a scan (PDF / JPEG / PNG)';

CREATE TABLE rec.preboarding_item_document (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  preboarding_item_id uuid NOT NULL,
  candidate_file_id  uuid NOT NULL,
  document_id        uuid NOT NULL,
  uploaded_via       text NOT NULL,
  removed_at         timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT preboarding_item_document_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT preboarding_item_document_item_fk FOREIGN KEY (tenant_id, preboarding_item_id)
    REFERENCES rec.preboarding_item (tenant_id, id),
  CONSTRAINT preboarding_item_document_file_fk FOREIGN KEY (tenant_id, candidate_file_id)
    REFERENCES rec.candidate_file (tenant_id, id),
  CONSTRAINT preboarding_item_document_file_uq UNIQUE (tenant_id, candidate_file_id),
  CONSTRAINT preboarding_item_document_via_ck CHECK (uploaded_via IN ('PORTAL','HR'))
);
CREATE INDEX preboarding_item_document_item_ix ON rec.preboarding_item_document (tenant_id, preboarding_item_id)
  WHERE removed_at IS NULL;
COMMENT ON TABLE rec.preboarding_item_document IS
  'Scans of a pre-boarding item (D-rec-dev4-03, BR-REC-048, C-02 scans only): candidate files of type '
  'REC_CANDIDATE_SENSITIVE uploaded through the candidate portal; HR still verifies the item.';
COMMENT ON COLUMN rec.preboarding_item_document.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.id IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.preboarding_item_id IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_document.candidate_file_id IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_document.document_id IS 'pii:P1 -> core.document (soft)';
COMMENT ON COLUMN rec.preboarding_item_document.uploaded_via IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.removed_at IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_document.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_document.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_document.version IS 'pii:P0';

CALL sys.enable_tenant_rls('rec.preboarding_item_document'::regclass);
CALL audit.attach_row_audit('rec.preboarding_item_document'::regclass);
CALL sys.attach_touch_trigger('rec.preboarding_item_document'::regclass);
GRANT SELECT, INSERT, UPDATE ON rec.preboarding_item_document TO yhrm_app_rec;
