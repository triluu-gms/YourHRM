-- pay: digital signature of PIT withholding certificates and transmission to the tax authority (BR-PAY-059 Phase 2,
-- Payroll phase 2, Dev3; [verify-legal] Nghị định 70/2025, Thông tư 32/2025).
--
--   * pay.pit_certificate_sign          one row per signing attempt of an ISSUED certificate through the signing
--                                       port (PENDING -> SIGNED | FAILED | CANCELLED). At most one SIGNED row per
--                                       certificate; when it is SIGNED pay.pit_certificate.signature_status becomes
--                                       SIGNED (the P1 column). The data signed is the certificate XML (its sha256).
--   * pay.pit_certificate_sign_transmission  one row per sending to the tax authority through the transmission port:
--                                       kind ISSUE (a signed ISSUED certificate, incl. a replacement) or CANCEL (the
--                                       notice for a cancelled / replaced certificate that was accepted before);
--                                       SENT -> ACCEPTED | REJECTED. At most one open or accepted row per certificate
--                                       and kind.
-- Nothing changes until someone signs: without a signing adapter the API answers 503 (feature off by default).
-- Expand only: two new tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.pit_certificate_sign (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  certificate_id     uuid NOT NULL,
  legal_entity_id    uuid NOT NULL,                          -- soft core.legal_entity
  status             text NOT NULL DEFAULT 'PENDING',        -- PENDING | SIGNED | FAILED | CANCELLED
  provider           text NOT NULL,                          -- adapter name
  provider_ref       text,                                   -- the provider's request id
  xml_sha256         text NOT NULL,                          -- data XML sent to sign
  signed_sha256      text,                                   -- signed XML returned
  signed_document_id uuid,                                   -- soft core.document (signed PDF / XML), when the provider returns one
  signer_subject     text,                                   -- certificate subject of the signer (organisation seal)
  signed_at          timestamptz,
  message            text,                                   -- provider's error / note
  requested_by       uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT pit_certificate_sign_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT pit_certificate_sign_cert_fk FOREIGN KEY (tenant_id, certificate_id)
    REFERENCES pay.pit_certificate (tenant_id, id),
  CONSTRAINT pit_certificate_sign_status_ck CHECK (status IN ('PENDING','SIGNED','FAILED','CANCELLED')),
  CONSTRAINT pit_certificate_sign_signed_ck CHECK (status <> 'SIGNED' OR (signed_at IS NOT NULL
    AND signed_sha256 IS NOT NULL))
);
CREATE UNIQUE INDEX pit_certificate_sign_open_uq ON pay.pit_certificate_sign (tenant_id, certificate_id)
  WHERE status IN ('PENDING','SIGNED');
CREATE INDEX pit_certificate_sign_le_ix ON pay.pit_certificate_sign (tenant_id, legal_entity_id, status);
COMMENT ON TABLE pay.pit_certificate_sign IS
  'Signing attempts of PIT withholding certificates through the signing port (BR-PAY-059 P2)';
COMMENT ON COLUMN pay.pit_certificate_sign.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.pit_certificate_sign.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.pit_certificate_sign.certificate_id IS 'pii:P0 certificate';
COMMENT ON COLUMN pay.pit_certificate_sign.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.pit_certificate_sign.status IS 'pii:P0 PENDING | SIGNED | FAILED | CANCELLED';
COMMENT ON COLUMN pay.pit_certificate_sign.provider IS 'pii:P0 signing adapter';
COMMENT ON COLUMN pay.pit_certificate_sign.provider_ref IS 'pii:P0 provider request id';
COMMENT ON COLUMN pay.pit_certificate_sign.xml_sha256 IS 'pii:P0 hash of the data signed';
COMMENT ON COLUMN pay.pit_certificate_sign.signed_sha256 IS 'pii:P0 hash of the signed XML';
COMMENT ON COLUMN pay.pit_certificate_sign.signed_document_id IS 'pii:P0 signed document (soft reference)';
COMMENT ON COLUMN pay.pit_certificate_sign.signer_subject IS 'pii:P0 organisation certificate subject';
COMMENT ON COLUMN pay.pit_certificate_sign.signed_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_certificate_sign.message IS 'pii:P0 provider message';
COMMENT ON COLUMN pay.pit_certificate_sign.requested_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.pit_certificate_sign.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_certificate_sign.updated_at IS 'pii:P0';

CREATE TABLE pay.pit_certificate_sign_transmission (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  certificate_id   uuid NOT NULL,
  sign_id          uuid,                                     -- the signature sent (ISSUE)
  legal_entity_id  uuid NOT NULL,                            -- soft core.legal_entity
  kind             text NOT NULL,                            -- ISSUE | CANCEL
  status           text NOT NULL DEFAULT 'SENT',             -- SENT | ACCEPTED | REJECTED
  gateway          text NOT NULL,                            -- adapter name
  reference        text,                                     -- tax authority's transaction id
  message          text,                                     -- tax authority's answer
  sent_at          timestamptz NOT NULL DEFAULT now(),
  answered_at      timestamptz,
  sent_by          uuid,
  CONSTRAINT pit_certificate_sign_transmission_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT pit_certificate_sign_transmission_cert_fk FOREIGN KEY (tenant_id, certificate_id)
    REFERENCES pay.pit_certificate (tenant_id, id),
  CONSTRAINT pit_certificate_sign_transmission_sign_fk FOREIGN KEY (tenant_id, sign_id)
    REFERENCES pay.pit_certificate_sign (tenant_id, id),
  CONSTRAINT pit_certificate_sign_transmission_kind_ck CHECK (kind IN ('ISSUE','CANCEL')),
  CONSTRAINT pit_certificate_sign_transmission_status_ck CHECK (status IN ('SENT','ACCEPTED','REJECTED')),
  CONSTRAINT pit_certificate_sign_transmission_issue_ck CHECK (kind <> 'ISSUE' OR sign_id IS NOT NULL)
);
CREATE UNIQUE INDEX pit_certificate_sign_transmission_open_uq
  ON pay.pit_certificate_sign_transmission (tenant_id, certificate_id, kind) WHERE status IN ('SENT','ACCEPTED');
CREATE INDEX pit_certificate_sign_transmission_le_ix
  ON pay.pit_certificate_sign_transmission (tenant_id, legal_entity_id, status);
COMMENT ON TABLE pay.pit_certificate_sign_transmission IS
  'Transmissions of PIT withholding certificates / cancellation notices to the tax authority (BR-PAY-059 P2)';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.certificate_id IS 'pii:P0 certificate';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.sign_id IS 'pii:P0 signature sent';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.legal_entity_id IS 'pii:P0 legal entity (soft reference)';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.kind IS 'pii:P0 ISSUE | CANCEL';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.status IS 'pii:P0 SENT | ACCEPTED | REJECTED';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.gateway IS 'pii:P0 transmission adapter';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.reference IS 'pii:P0 tax authority transaction id';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.message IS 'pii:P0 tax authority answer';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.sent_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.answered_at IS 'pii:P0';
COMMENT ON COLUMN pay.pit_certificate_sign_transmission.sent_by IS 'pii:P1 user account';

CALL sys.enable_tenant_rls('pay.pit_certificate_sign'::regclass);
CALL sys.enable_tenant_rls('pay.pit_certificate_sign_transmission'::regclass);
CALL audit.attach_row_audit('pay.pit_certificate_sign'::regclass);
CALL audit.attach_row_audit('pay.pit_certificate_sign_transmission'::regclass);
GRANT SELECT, INSERT, UPDATE ON pay.pit_certificate_sign, pay.pit_certificate_sign_transmission TO yhrm_app_pay;
-- the P1 certificate's signature status becomes SIGNED once a signature is (amounts stay write-once)
GRANT UPDATE (signature_status) ON pay.pit_certificate TO yhrm_app_pay;
