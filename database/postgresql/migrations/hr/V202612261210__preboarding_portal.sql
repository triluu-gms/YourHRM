-- hr (Dev3 ppl-p2): pre-hire portal for DIRECT hires (BR-PPL-061, US-PPL-0xx).
-- Recruitment owns the pre-boarding of hires coming from an offer (rec.preboarding_item, candidate portal; the person
-- arrives with source REC_HANDOFF): People does not open a second portal for them. For a direct hire approved before
-- its start date People prepares the item list; HR issues a single-tenant, time-limited, revocable link (HMAC signed,
-- only the SHA-256 of the secret is stored, like rec.candidate_portal_token) and hands it to the new hire (Core has no
-- external e-mail yet). The new hire fills in contact data, uploads scans and acknowledges the privacy notice; HR
-- verifies, rejects or waives each item.
--   * hr.preboarding_invitation  one live per employment; the link and its state.
--   * hr.preboarding_item        one per item of the catalogue (PreboardingCatalogue); TEXT values are P2 plaintext,
--                                P3 values (SI number) are sealed with the person's subject key; files live in Core's
--                                document service (HR_PREBOARDING_DOCUMENT, owner hr.preboarding_item).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE hr.preboarding_invitation (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  employment_id     uuid NOT NULL,
  person_id         uuid NOT NULL,
  legal_entity_id   uuid NOT NULL,
  status            text NOT NULL DEFAULT 'PREPARED',
  secret_sha256     bytea,
  issued_at         timestamptz,
  expires_at        timestamptz,
  idle_seconds      int NOT NULL DEFAULT 1800,
  last_used_at      timestamptz,
  use_count         int NOT NULL DEFAULT 0,
  submitted_at      timestamptz,
  completed_at      timestamptz,
  closed_reason     text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT preboarding_invitation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT preboarding_invitation_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT preboarding_invitation_status_ck CHECK (status IN ('PREPARED','OPEN','SUBMITTED','COMPLETED','EXPIRED',
                                                                'CANCELLED')),
  CONSTRAINT preboarding_invitation_link_ck CHECK (status NOT IN ('OPEN','SUBMITTED')
                                                   OR (secret_sha256 IS NOT NULL AND expires_at IS NOT NULL)),
  CONSTRAINT preboarding_invitation_idle_ck CHECK (idle_seconds BETWEEN 60 AND 86400)
);
CREATE UNIQUE INDEX preboarding_invitation_live_uq ON hr.preboarding_invitation (tenant_id, employment_id)
  WHERE status IN ('PREPARED','OPEN','SUBMITTED');
CREATE INDEX preboarding_invitation_status_ix ON hr.preboarding_invitation (tenant_id, status, expires_at);
COMMENT ON TABLE hr.preboarding_invitation IS 'Pre-hire portal link of a direct hire (BR-PPL-061); REC_HANDOFF hires use Recruitment''s portal.';
COMMENT ON COLUMN hr.preboarding_invitation.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.id IS 'pii:P0 link id (part of the signed link)';
COMMENT ON COLUMN hr.preboarding_invitation.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.preboarding_invitation.person_id IS 'pii:P1 person (subject key of sealed values)';
COMMENT ON COLUMN hr.preboarding_invitation.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.status IS 'pii:P0 PREPARED | OPEN | SUBMITTED | COMPLETED | EXPIRED | CANCELLED';
COMMENT ON COLUMN hr.preboarding_invitation.secret_sha256 IS 'pii:P0 SHA-256 of the link secret (the secret itself is never stored)';
COMMENT ON COLUMN hr.preboarding_invitation.issued_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.expires_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.idle_seconds IS 'pii:P0 sliding session idle limit';
COMMENT ON COLUMN hr.preboarding_invitation.last_used_at IS 'pii:P1';
COMMENT ON COLUMN hr.preboarding_invitation.use_count IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.submitted_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.completed_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.closed_reason IS 'pii:P1';
COMMENT ON COLUMN hr.preboarding_invitation.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.preboarding_invitation.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_invitation.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.preboarding_invitation.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.preboarding_item (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  invitation_id        uuid NOT NULL,
  employment_id        uuid NOT NULL,
  item_code            text NOT NULL,
  value_kind           text NOT NULL,
  mandatory            boolean NOT NULL,
  value_text           text,
  value_enc            bytea,
  value_last4          text,
  subject_key_version  int,
  document_id          uuid,
  status               text NOT NULL DEFAULT 'PENDING',
  submitted_at         timestamptz,
  rejection_reason     text,
  reviewed_by          uuid,
  reviewed_at          timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT preboarding_item_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT preboarding_item_invitation_fk FOREIGN KEY (tenant_id, invitation_id) REFERENCES hr.preboarding_invitation (tenant_id, id),
  CONSTRAINT preboarding_item_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT preboarding_item_kind_ck CHECK (value_kind IN ('TEXT','SENSITIVE','DOCUMENT','CONSENT')),
  CONSTRAINT preboarding_item_status_ck CHECK (status IN ('PENDING','SUBMITTED','VERIFIED','REJECTED','WAIVED')),
  CONSTRAINT preboarding_item_text_ck CHECK (value_text IS NULL OR length(value_text) <= 1000),
  CONSTRAINT preboarding_item_sealed_ck CHECK (value_enc IS NULL OR subject_key_version IS NOT NULL),
  CONSTRAINT preboarding_item_reject_ck CHECK (status <> 'REJECTED' OR rejection_reason IS NOT NULL)
);
CREATE UNIQUE INDEX preboarding_item_code_uq ON hr.preboarding_item (tenant_id, invitation_id, item_code);
CREATE INDEX preboarding_item_employment_ix ON hr.preboarding_item (tenant_id, employment_id);
COMMENT ON TABLE hr.preboarding_item IS 'One pre-hire item (contact, scan, consent ...) of a direct hire (BR-PPL-061).';
COMMENT ON COLUMN hr.preboarding_item.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.id IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.invitation_id IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.preboarding_item.item_code IS 'pii:P0 PreboardingCatalogue code';
COMMENT ON COLUMN hr.preboarding_item.value_kind IS 'pii:P0 TEXT | SENSITIVE | DOCUMENT | CONSENT';
COMMENT ON COLUMN hr.preboarding_item.mandatory IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.value_text IS 'pii:P2 contact data / address typed by the new hire';
COMMENT ON COLUMN hr.preboarding_item.value_enc IS 'pii:P3 sealed value (SI number) under the person subject key';
COMMENT ON COLUMN hr.preboarding_item.value_last4 IS 'pii:P1 last 4 characters for display';
COMMENT ON COLUMN hr.preboarding_item.subject_key_version IS 'pii:P0 version of the person subject key';
COMMENT ON COLUMN hr.preboarding_item.document_id IS 'pii:P1 uploaded file (core.document, soft)';
COMMENT ON COLUMN hr.preboarding_item.status IS 'pii:P0 PENDING | SUBMITTED | VERIFIED | REJECTED | WAIVED';
COMMENT ON COLUMN hr.preboarding_item.submitted_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.rejection_reason IS 'pii:P1 why HR rejected it (shown to the new hire)';
COMMENT ON COLUMN hr.preboarding_item.reviewed_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.preboarding_item.reviewed_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.preboarding_item.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.preboarding_item.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.preboarding_item.version IS 'pii:P0 optimistic lock';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['hr.preboarding_invitation','hr.preboarding_item']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL audit.attach_row_audit(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON hr.preboarding_invitation, hr.preboarding_item TO yhrm_app_hr;
