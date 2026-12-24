-- att: collective overtime agreement of a legal entity (D-ta-dev3-04, BR-ATT-043; T&A phase 2 round 2 Dev3).
--
--   * att.ot_agreement   the overtime agreement a legal entity has signed with its employees in advance (thỏa thuận
--                        làm thêm giờ chung), Pattern A (valid_from / valid_to exclusive), at most one per legal entity
--                        on a date. It carries the reference of the signed text and the Core document holding it
--                        (type ATT_OT_AGREEMENT, owner = the legal entity). An OT_DETECTION policy set in AUTO mode can
--                        be assigned only where such an agreement is in force, and detected overtime is approved
--                        without a person only on a date the agreement covers (BLLĐ 2019 Art. 107(2) consent,
--                        [verify-legal]); otherwise the detection behaves as CONFIRM.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.ot_agreement (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id  uuid NOT NULL,                      -- -> core.legal_entity (soft)
  reference_no     text NOT NULL,
  document_id      uuid NOT NULL,                      -- -> core.document (soft), type ATT_OT_AGREEMENT
  valid_from       date NOT NULL,
  valid_to         date,                               -- EXCLUSIVE; NULL = open
  valid_during     daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT ot_agreement_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT ot_agreement_ref_ck CHECK (length(btrim(reference_no)) BETWEEN 1 AND 200),
  CONSTRAINT ot_agreement_note_ck CHECK (note IS NULL OR length(note) <= 1000),
  CONSTRAINT ot_agreement_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT ot_agreement_ex EXCLUDE USING gist
    (tenant_id WITH =, legal_entity_id WITH =, valid_during WITH &&)
);
COMMENT ON TABLE att.ot_agreement IS
  'Collective overtime agreement of a legal entity (D-ta-dev3-04): required for AUTO approval of detected overtime';
COMMENT ON COLUMN att.ot_agreement.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.ot_agreement.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.ot_agreement.legal_entity_id IS 'pii:P0 legal entity that signed the agreement';
COMMENT ON COLUMN att.ot_agreement.reference_no IS 'pii:P0 number / title of the signed agreement';
COMMENT ON COLUMN att.ot_agreement.document_id IS 'pii:P0 Core document with the signed text (ATT_OT_AGREEMENT)';
COMMENT ON COLUMN att.ot_agreement.valid_from IS 'pii:P0 first day in force';
COMMENT ON COLUMN att.ot_agreement.valid_to IS 'pii:P0 exclusive end, NULL = open';
COMMENT ON COLUMN att.ot_agreement.valid_during IS 'pii:P0 generated range';
COMMENT ON COLUMN att.ot_agreement.note IS 'pii:P1 free note';
COMMENT ON COLUMN att.ot_agreement.created_at IS 'pii:P0';
COMMENT ON COLUMN att.ot_agreement.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.ot_agreement.updated_at IS 'pii:P0';
COMMENT ON COLUMN att.ot_agreement.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN att.ot_agreement.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.ot_agreement'::regclass);
CALL sys.attach_touch_trigger('att.ot_agreement'::regclass);
CALL audit.attach_row_audit('att.ot_agreement'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.ot_agreement TO yhrm_app_att;
