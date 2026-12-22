-- core: e-signature requests of documents (BR-CORE-103, Dev4 core-p2).
-- One row per envelope sent to the provider (shared.common.esign.ESignatureProvider); at most one open (SENT) request
-- per document. The signed PDF becomes a new document version (source SIGNED); the certificate evidence and the
-- provider's audit trail are kept here.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.esign_request (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  document_id        uuid NOT NULL,
  source_version_no  int  NOT NULL,
  provider           text NOT NULL,
  provider_ref       text,
  status             text NOT NULL DEFAULT 'SENT',
  signers            jsonb NOT NULL,               -- [{order, name, email, status, signedAt, declineReason}]
  message            text,
  signed_version_no  int,
  evidence           jsonb,                        -- {certificates: [...], auditTrail: [...]}
  failure_reason     text,
  requested_by       uuid,
  requested_at       timestamptz NOT NULL DEFAULT now(),
  last_checked_at    timestamptz,
  finished_at        timestamptz,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT esign_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT esign_request_doc_fk FOREIGN KEY (tenant_id, document_id) REFERENCES core.document (tenant_id, id),
  CONSTRAINT esign_request_status_ck CHECK (status IN ('SENT','SIGNED','DECLINED','EXPIRED','CANCELLED','FAILED')),
  CONSTRAINT esign_request_finished_ck CHECK ((status = 'SENT') = (finished_at IS NULL)),
  CONSTRAINT esign_request_signed_ck CHECK ((status = 'SIGNED') = (signed_version_no IS NOT NULL))
);
CREATE UNIQUE INDEX esign_request_open_uq ON core.esign_request (tenant_id, document_id) WHERE status = 'SENT';
CREATE INDEX esign_request_doc_ix ON core.esign_request (tenant_id, document_id, requested_at DESC);
COMMENT ON TABLE core.esign_request IS '[P2] BR-CORE-103: e-signature envelopes of documents.';
COMMENT ON COLUMN core.esign_request.signers IS 'pii:P1 signer names and work e-mail addresses';
COMMENT ON COLUMN core.esign_request.evidence IS 'pii:P1 certificate subjects (names) and the provider audit trail';
CALL sys.enable_tenant_rls('core.esign_request');
GRANT SELECT, INSERT, UPDATE ON core.esign_request TO yhrm_app_core;
CALL audit.attach_row_audit('core.esign_request');
