-- core (Phase 2, Dev1 core-p2): positions as budgeted seats (BR-CORE-022..024) and reorganisation packages
-- (BR-CORE-013..015).
--
-- 1. core.position: optimistic lock over the whole history (version, updated_at/by), like core.org_unit.
-- 2. core.position_version.reorg_package_id: the package that moved / closed the position (BR-CORE-014 mapping).
-- 3. core.reorg_package: description, main legal entity (workflow conditions and scope), retro justification and the
--    payroll lock seen at submit (BR-CORE-015), submit / approval / cancel bookkeeping, activation error.
-- 4. core.reorg_change.error_message, core.reorg_mapping employee snapshot (soft reference + display label).
-- 5. core.ext_rec_requisition: Core's projection of live requisitions per position (C-17, fed by
--    rec.RequisitionStatusChanged), for "in recruitment" in the position occupancy (BR-CORE-024).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- 1. position anchor -------------------------------------------------------------------------------------------
ALTER TABLE core.position ADD COLUMN version int NOT NULL DEFAULT 0;
ALTER TABLE core.position ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE core.position ADD COLUMN updated_by uuid;
COMMENT ON COLUMN core.position.version IS 'pii:P0 optimistic lock token over the position''s whole history';
COMMENT ON COLUMN core.position.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.position.updated_by IS 'pii:P1 user account id';
CALL sys.attach_touch_trigger('core.position'::regclass);
CALL audit.attach_row_audit('core.position'::regclass);

-- 2. position version: package reference ------------------------------------------------------------------------
ALTER TABLE core.position_version ADD COLUMN reorg_package_id uuid;
COMMENT ON COLUMN core.position_version.reorg_package_id IS 'pii:P0 reorg package that created this version (BR-CORE-014)';
ALTER TABLE core.position_version ADD CONSTRAINT position_version_reorg_fk
  FOREIGN KEY (tenant_id, reorg_package_id) REFERENCES core.reorg_package (tenant_id, id) NOT VALID;
ALTER TABLE core.position_version VALIDATE CONSTRAINT position_version_reorg_fk;
CREATE INDEX position_version_reports_ix ON core.position_version (tenant_id, reports_to_position_id)
  WHERE reports_to_position_id IS NOT NULL;

-- 3. reorg package ------------------------------------------------------------------------------------------------
ALTER TABLE core.reorg_package ADD COLUMN description text;
ALTER TABLE core.reorg_package ADD COLUMN legal_entity_id uuid;
ALTER TABLE core.reorg_package ADD COLUMN retro_reason text;
ALTER TABLE core.reorg_package ADD COLUMN payroll_locked_through date;
ALTER TABLE core.reorg_package ADD COLUMN submitted_at timestamptz;
ALTER TABLE core.reorg_package ADD COLUMN submitted_by uuid;
ALTER TABLE core.reorg_package ADD COLUMN decided_at timestamptz;
ALTER TABLE core.reorg_package ADD COLUMN cancel_reason text;
ALTER TABLE core.reorg_package ADD COLUMN error_message text;
COMMENT ON COLUMN core.reorg_package.description IS 'pii:P1 free text of the HR admin';
COMMENT ON COLUMN core.reorg_package.legal_entity_id IS 'pii:P0 main legal entity (workflow conditions, scope)';
COMMENT ON COLUMN core.reorg_package.retro_reason IS 'pii:P1 justification of a retroactive package (BR-CORE-015)';
COMMENT ON COLUMN core.reorg_package.payroll_locked_through IS
  'pii:P0 latest locked payroll day of the affected legal entities seen at submit (C-16, IF-PAY-P-20)';
COMMENT ON COLUMN core.reorg_package.submitted_at IS 'pii:P0';
COMMENT ON COLUMN core.reorg_package.submitted_by IS 'pii:P1 user account id';
COMMENT ON COLUMN core.reorg_package.decided_at IS 'pii:P0 approval / rejection time';
COMMENT ON COLUMN core.reorg_package.cancel_reason IS 'pii:P1';
COMMENT ON COLUMN core.reorg_package.error_message IS 'pii:P1 why the last activation attempt failed';
ALTER TABLE core.reorg_package ADD CONSTRAINT reorg_package_le_fk
  FOREIGN KEY (tenant_id, legal_entity_id) REFERENCES core.legal_entity (tenant_id, id) NOT VALID;
ALTER TABLE core.reorg_package VALIDATE CONSTRAINT reorg_package_le_fk;
CREATE INDEX reorg_package_due_ix ON core.reorg_package (tenant_id, effective_date) WHERE status = 'SCHEDULED';

-- 4. change / mapping -------------------------------------------------------------------------------------------
ALTER TABLE core.reorg_change ADD COLUMN error_message text;
COMMENT ON COLUMN core.reorg_change.error_message IS 'pii:P1';
ALTER TABLE core.reorg_mapping ADD COLUMN employee_no text;
ALTER TABLE core.reorg_mapping ADD COLUMN employee_name text;
COMMENT ON COLUMN core.reorg_mapping.employee_no IS 'pii:P1 snapshot of hr.employment.employee_no (display only)';
COMMENT ON COLUMN core.reorg_mapping.employee_name IS 'pii:P1 snapshot of the employee''s display name (display only)';
CREATE UNIQUE INDEX reorg_mapping_position_uq ON core.reorg_mapping (tenant_id, reorg_package_id, position_id)
  WHERE mapping_type = 'POSITION';
CREATE UNIQUE INDEX reorg_mapping_employee_uq ON core.reorg_mapping (tenant_id, reorg_package_id, employment_id)
  WHERE mapping_type = 'EMPLOYEE';

-- 5. projection of live requisitions (C-17) ----------------------------------------------------------------------
CREATE TABLE core.ext_rec_requisition (
  tenant_id        uuid NOT NULL,
  requisition_id   uuid NOT NULL,                -- -> rec.requisition (soft)
  code             text NOT NULL,
  legal_entity_id  uuid,
  org_unit_id      uuid,
  position_id      uuid,
  status           text NOT NULL,
  vacancies        int NOT NULL DEFAULT 0,
  filled_count     int NOT NULL DEFAULT 0,
  reserved_count   int NOT NULL DEFAULT 0,
  open_vacancies   int NOT NULL DEFAULT 0,
  effective_date   date,
  last_event_id    uuid,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT ext_rec_requisition_pk PRIMARY KEY (tenant_id, requisition_id)
);
CREATE INDEX ext_rec_requisition_position_ix ON core.ext_rec_requisition (tenant_id, position_id)
  WHERE position_id IS NOT NULL;
CREATE INDEX ext_rec_requisition_unit_ix ON core.ext_rec_requisition (tenant_id, org_unit_id);
COMMENT ON TABLE core.ext_rec_requisition IS
  'Projection of recruitment requisitions (rec.RequisitionStatusChanged, C-17) for position occupancy (BR-CORE-024) '
  'and reorg impact; owner of the data is rec';
COMMENT ON COLUMN core.ext_rec_requisition.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.requisition_id IS 'pii:P0 soft reference to rec.requisition';
COMMENT ON COLUMN core.ext_rec_requisition.code IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.org_unit_id IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.position_id IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.status IS 'pii:P0 requisition status after the last event';
COMMENT ON COLUMN core.ext_rec_requisition.vacancies IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.filled_count IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.reserved_count IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.open_vacancies IS 'pii:P0 vacancies - filled - reserved';
COMMENT ON COLUMN core.ext_rec_requisition.effective_date IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.last_event_id IS 'pii:P0 last applied rec event (ordering / diagnostics)';
COMMENT ON COLUMN core.ext_rec_requisition.created_at IS 'pii:P0';
COMMENT ON COLUMN core.ext_rec_requisition.updated_at IS 'pii:P0';
CALL sys.enable_tenant_rls('core.ext_rec_requisition'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON core.ext_rec_requisition TO yhrm_app_core;
