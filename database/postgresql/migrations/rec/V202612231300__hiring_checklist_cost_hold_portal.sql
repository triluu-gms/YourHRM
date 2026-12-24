-- rec (Dev4, BRD 05 §4.8-4.10): tables the frozen 006_rec.sql baseline lacks for pre-boarding, cost, privacy and the
-- candidate portal.
--
-- rec.preboarding_item_type (BR-REC-048, C-02, C-13): the tenant's configurable pre-boarding checklist. Scans only,
--   never a deposit or an original document (no item code containing DEPOSIT / ORIGINAL); the judicial record is
--   disabled by default and needs a legal-basis note to be enabled. Items of an application are copied from it into
--   rec.preboarding_item when the checklist opens.
-- rec.recruitment_cost (BR-REC-058, P10, R-05/R-06): cost records per posting / opening / requisition / source, VND.
--   The BRD §6 entity recruitment_cost had no table (yhrm-recruitment Known conflicts #5).
-- rec.candidate_legal_hold (BR-REC-062): a hold suspends anonymisation / deletion of the candidate (retention handler,
--   DSR erasure) with a reason and a review date. At most one active hold per candidate. History is kept.
-- rec.candidate_portal_token (C25, NFR-REC-011; GAP-052: SaaS has no candidate identity yet): magic links of the
--   candidate portal. Only the SHA-256 of the secret is stored; single tenant (the token names its tenant and the
--   row is RLS-protected), time-limited (expires_at) and 30 min idle (last_used_at + idle_seconds).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE rec.preboarding_item_type (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  code               text NOT NULL,
  name_vi            text NOT NULL,
  name_en            text,
  value_kind         text NOT NULL,
  handoff_group      text NOT NULL,
  requires_document  boolean NOT NULL DEFAULT false,
  is_mandatory       boolean NOT NULL DEFAULT true,
  is_sensitive       boolean NOT NULL DEFAULT false,
  is_enabled         boolean NOT NULL DEFAULT true,
  legal_basis_note   text,
  sort_order         int NOT NULL DEFAULT 100,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT preboarding_item_type_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT preboarding_item_type_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT preboarding_item_type_code_ck CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'
                                                  AND code !~ '(DEPOSIT|ORIGINAL|DAT_COC|BAN_GOC)'),
  CONSTRAINT preboarding_item_type_kind_ck CHECK (value_kind IN ('CCCD','PASSPORT','TAX_CODE','SI_NUMBER',
                                                                 'BANK_ACCOUNT','TEXT','DATE','NONE')),
  CONSTRAINT preboarding_item_type_group_ck CHECK (handoff_group IN ('PERSON','STATUTORY','BANK','DOCUMENTS')),
  CONSTRAINT preboarding_item_type_input_ck CHECK (value_kind <> 'NONE' OR requires_document),
  CONSTRAINT preboarding_item_type_judicial_ck CHECK (code <> 'JUDICIAL_RECORD' OR NOT is_enabled
                                                      OR legal_basis_note IS NOT NULL),
  CONSTRAINT preboarding_item_type_sensitive_ck CHECK (code NOT IN ('JUDICIAL_RECORD','HEALTH_CERT','ID_SCAN')
                                                       OR is_sensitive)
);
COMMENT ON TABLE rec.preboarding_item_type IS
  'Tenant pre-boarding checklist (BR-REC-048). Scans only (C-02: no deposit / original item); JUDICIAL_RECORD is off '
  'by default and needs legal_basis_note to be enabled (C-13).';
COMMENT ON COLUMN rec.preboarding_item_type.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.id IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.code IS 'pii:P0 item code, = rec.preboarding_item.item_type_code';
COMMENT ON COLUMN rec.preboarding_item_type.name_vi IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.name_en IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.value_kind IS 'pii:P0 validation of the value (CCCD 12 digits, MST, SI number, bank account ...); NONE = document only';
COMMENT ON COLUMN rec.preboarding_item_type.handoff_group IS 'pii:P0 hand-off group of BRD 05 §7.3 the value belongs to';
COMMENT ON COLUMN rec.preboarding_item_type.requires_document IS 'pii:P0 a scan (Core document) is required';
COMMENT ON COLUMN rec.preboarding_item_type.is_mandatory IS 'pii:P0 needed for Ready to hire (BR-REC-049)';
COMMENT ON COLUMN rec.preboarding_item_type.is_sensitive IS 'pii:P0 sensitive class (C-10): health, judicial record, ID scan';
COMMENT ON COLUMN rec.preboarding_item_type.is_enabled IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.legal_basis_note IS 'pii:P0 why the item may be collected (C-13)';
COMMENT ON COLUMN rec.preboarding_item_type.sort_order IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_type.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.preboarding_item_type.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.preboarding_item_type.version IS 'pii:P0';

CREATE TABLE rec.recruitment_cost (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  category          text NOT NULL,
  amount            sys.money_amount NOT NULL,
  currency_code     sys.currency_code NOT NULL DEFAULT 'VND',
  incurred_on       date NOT NULL,
  legal_entity_id   uuid,
  org_unit_id       uuid,
  requisition_id    uuid,
  job_opening_id    uuid,
  job_posting_id    uuid,
  referral_id       uuid,
  source_channel    text,
  vendor_name       text,
  description       text,
  status            text NOT NULL DEFAULT 'ACTIVE',
  void_reason       text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT recruitment_cost_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT recruitment_cost_requisition_fk FOREIGN KEY (tenant_id, requisition_id) REFERENCES rec.requisition (tenant_id, id),
  CONSTRAINT recruitment_cost_opening_fk FOREIGN KEY (tenant_id, job_opening_id) REFERENCES rec.job_opening (tenant_id, id),
  CONSTRAINT recruitment_cost_posting_fk FOREIGN KEY (tenant_id, job_posting_id) REFERENCES rec.job_posting (tenant_id, id),
  CONSTRAINT recruitment_cost_referral_fk FOREIGN KEY (tenant_id, referral_id) REFERENCES rec.referral (tenant_id, id),
  CONSTRAINT recruitment_cost_category_ck CHECK (category IN ('JOB_BOARD','AGENCY','REFERRAL_BONUS','ASSESSMENT',
                                                              'EVENT','ADVERTISING','OTHER')),
  CONSTRAINT recruitment_cost_amount_ck CHECK (amount >= 0),
  CONSTRAINT recruitment_cost_status_ck CHECK (status IN ('ACTIVE','VOIDED')),
  CONSTRAINT recruitment_cost_void_ck CHECK (status <> 'VOIDED' OR void_reason IS NOT NULL),
  CONSTRAINT recruitment_cost_target_ck CHECK (requisition_id IS NOT NULL OR job_opening_id IS NOT NULL
                                               OR job_posting_id IS NOT NULL OR source_channel IS NOT NULL
                                               OR org_unit_id IS NOT NULL OR legal_entity_id IS NOT NULL)
);
CREATE INDEX recruitment_cost_period_ix ON rec.recruitment_cost (tenant_id, incurred_on) WHERE status = 'ACTIVE';
CREATE INDEX recruitment_cost_requisition_ix ON rec.recruitment_cost (tenant_id, requisition_id)
  WHERE requisition_id IS NOT NULL;
CREATE UNIQUE INDEX recruitment_cost_referral_uq ON rec.recruitment_cost (tenant_id, referral_id)
  WHERE referral_id IS NOT NULL AND status = 'ACTIVE';
COMMENT ON TABLE rec.recruitment_cost IS
  'Recruitment cost records (BR-REC-058) per posting / opening / requisition / source, VND; voided, never deleted. '
  'A referral bonus instruction (P9) records one REFERRAL_BONUS row.';
COMMENT ON COLUMN rec.recruitment_cost.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.id IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.category IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.amount IS 'pii:P1 business cost (a referral bonus is reported in aggregates only)';
COMMENT ON COLUMN rec.recruitment_cost.currency_code IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.incurred_on IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.legal_entity_id IS 'pii:P0 -> core.legal_entity (soft)';
COMMENT ON COLUMN rec.recruitment_cost.org_unit_id IS 'pii:P0 -> core.org_unit (soft)';
COMMENT ON COLUMN rec.recruitment_cost.requisition_id IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.job_opening_id IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.job_posting_id IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.referral_id IS 'pii:P1';
COMMENT ON COLUMN rec.recruitment_cost.source_channel IS 'pii:P0 application source channel code';
COMMENT ON COLUMN rec.recruitment_cost.vendor_name IS 'pii:P1';
COMMENT ON COLUMN rec.recruitment_cost.description IS 'pii:P1 no personal data (UI hint)';
COMMENT ON COLUMN rec.recruitment_cost.status IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.void_reason IS 'pii:P1';
COMMENT ON COLUMN rec.recruitment_cost.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.recruitment_cost.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.recruitment_cost.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.recruitment_cost.version IS 'pii:P0';

CREATE TABLE rec.candidate_legal_hold (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  candidate_id    uuid NOT NULL,
  reason          text NOT NULL,
  review_on       date NOT NULL,
  placed_by       uuid,
  placed_at       timestamptz NOT NULL DEFAULT now(),
  released_at     timestamptz,
  released_by     uuid,
  release_reason  text,
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT candidate_legal_hold_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT candidate_legal_hold_candidate_fk FOREIGN KEY (tenant_id, candidate_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT candidate_legal_hold_release_ck CHECK ((released_at IS NULL) = (release_reason IS NULL))
);
CREATE UNIQUE INDEX candidate_legal_hold_active_uq ON rec.candidate_legal_hold (tenant_id, candidate_id)
  WHERE released_at IS NULL;
COMMENT ON TABLE rec.candidate_legal_hold IS
  'Legal hold of a candidate (BR-REC-062): while active, retention anonymisation and DSR erasure skip the candidate.';
COMMENT ON COLUMN rec.candidate_legal_hold.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.candidate_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_legal_hold.reason IS 'pii:P2 dispute / investigation reference, kept as hold evidence';
COMMENT ON COLUMN rec.candidate_legal_hold.review_on IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.placed_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_legal_hold.placed_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.released_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.released_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_legal_hold.release_reason IS 'pii:P2';
COMMENT ON COLUMN rec.candidate_legal_hold.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_legal_hold.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_legal_hold.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_legal_hold.version IS 'pii:P0';

CREATE TABLE rec.candidate_portal_token (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  candidate_id    uuid NOT NULL,
  application_id  uuid,
  purpose         text NOT NULL,
  secret_sha256   bytea NOT NULL,
  expires_at      timestamptz NOT NULL,
  idle_seconds    int NOT NULL DEFAULT 1800,
  last_used_at    timestamptz,
  use_count       int NOT NULL DEFAULT 0,
  revoked_at      timestamptz,
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT candidate_portal_token_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT candidate_portal_token_candidate_fk FOREIGN KEY (tenant_id, candidate_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT candidate_portal_token_application_fk FOREIGN KEY (tenant_id, candidate_id, application_id)
    REFERENCES rec.application (tenant_id, candidate_id, id),
  CONSTRAINT candidate_portal_token_purpose_ck CHECK (purpose IN ('PREBOARDING','PRIVACY')),
  CONSTRAINT candidate_portal_token_app_ck CHECK (purpose <> 'PREBOARDING' OR application_id IS NOT NULL),
  CONSTRAINT candidate_portal_token_idle_ck CHECK (idle_seconds BETWEEN 60 AND 86400),
  CONSTRAINT candidate_portal_token_hash_ck CHECK (length(secret_sha256) = 32)
);
CREATE INDEX candidate_portal_token_candidate_ix ON rec.candidate_portal_token (tenant_id, candidate_id);
COMMENT ON TABLE rec.candidate_portal_token IS
  'Candidate portal magic links (C25 stand-in until SaaS offers candidate identity, GAP-052; NFR-REC-011): signed, '
  'single-tenant, time-limited, 30 min idle. Only the SHA-256 of the secret is kept.';
COMMENT ON COLUMN rec.candidate_portal_token.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.candidate_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_portal_token.application_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_portal_token.purpose IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.secret_sha256 IS 'pii:P0 SHA-256 of the link secret (credential hash)';
COMMENT ON COLUMN rec.candidate_portal_token.expires_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.idle_seconds IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.last_used_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.use_count IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.revoked_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_portal_token.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_portal_token.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_portal_token.version IS 'pii:P0';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['rec.preboarding_item_type','rec.recruitment_cost','rec.candidate_legal_hold',
                           'rec.candidate_portal_token']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL audit.attach_row_audit(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON rec.preboarding_item_type, rec.recruitment_cost, rec.candidate_legal_hold,
  rec.candidate_portal_token TO yhrm_app_rec;
