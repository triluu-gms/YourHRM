-- hr: legal basis (căn cứ pháp lý) of HR decisions (BR-PPL-130; review 2026-12-07 §3.2, Q11).
-- Q11 default (PO to confirm): a catalogue per decision type that HR can edit, and the text actually used on each
-- decision (copied from the catalogue when the decision is issued, editable until it is signed).
--   * hr.decision.legal_basis              the "Căn cứ ..." lines printed on this decision (merge field decision.legal_basis)
--   * hr.decision_legal_basis_template     the tenant's catalogue: one text per decision type; a type with no row uses the
--                                          built-in generic default of the application (DecisionLegalBasis.DEFAULTS,
--                                          marked [verify-legal]); deleting a row restores that default
-- Expand only: the new column is nullable (decisions issued before this migration have no legal basis).
-- No seed rows: tenant data is not a migration (ADR-0031 §6); the generic defaults live in the application.
SET lock_timeout = '3s';

ALTER TABLE hr.decision ADD COLUMN IF NOT EXISTS legal_basis text;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.decision'::regclass AND conname = 'decision_legal_basis_len_ck') THEN
    ALTER TABLE hr.decision ADD CONSTRAINT decision_legal_basis_len_ck
      CHECK (legal_basis IS NULL OR length(legal_basis) <= 4000) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.decision VALIDATE CONSTRAINT decision_legal_basis_len_ck;

COMMENT ON COLUMN hr.decision.legal_basis IS
  'pii:P1 legal basis lines (căn cứ pháp lý) printed on the decision, BR-PPL-130; copied from hr.decision_legal_basis_template or the built-in default at issue, editable until SIGNED';

CREATE TABLE hr.decision_legal_basis_template (
  tenant_id           uuid NOT NULL,
  id                  uuid NOT NULL DEFAULT sys.uuid_v7(),
  decision_type_code  text NOT NULL,                        -- DecisionService.TYPES
  legal_basis         text NOT NULL,
  created_at          timestamptz NOT NULL DEFAULT now(),
  created_by          uuid,
  updated_at          timestamptz NOT NULL DEFAULT now(),
  updated_by          uuid,
  version             int NOT NULL DEFAULT 0,
  CONSTRAINT decision_legal_basis_template_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT decision_legal_basis_template_type_uq UNIQUE (tenant_id, decision_type_code),
  CONSTRAINT decision_legal_basis_template_len_ck CHECK (length(legal_basis) BETWEEN 1 AND 4000)
);

COMMENT ON TABLE hr.decision_legal_basis_template IS
  'Tenant catalogue of the legal basis per HR decision type (BR-PPL-130, Q11); no row = the built-in generic default';
COMMENT ON COLUMN hr.decision_legal_basis_template.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN hr.decision_legal_basis_template.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN hr.decision_legal_basis_template.decision_type_code IS 'pii:P0 decision type (DecisionService.TYPES)';
COMMENT ON COLUMN hr.decision_legal_basis_template.legal_basis IS 'pii:P1 default legal basis lines for decisions of this type';
COMMENT ON COLUMN hr.decision_legal_basis_template.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.decision_legal_basis_template.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.decision_legal_basis_template.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.decision_legal_basis_template.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.decision_legal_basis_template.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('hr.decision_legal_basis_template'::regclass);
CALL audit.attach_row_audit('hr.decision_legal_basis_template'::regclass);
CALL sys.attach_touch_trigger('hr.decision_legal_basis_template'::regclass);

GRANT SELECT, INSERT, UPDATE, DELETE ON hr.decision_legal_basis_template TO yhrm_app_hr;
