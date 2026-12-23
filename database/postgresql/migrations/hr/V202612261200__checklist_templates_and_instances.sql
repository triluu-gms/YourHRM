-- hr (Dev3 ppl-p2): on/offboarding and transfer checklists (BR-PPL-060 templates, BR-PPL-063 dashboard and reminders,
-- BR-PPL-062 department clearance tasks). The frozen baseline has the P2 shells hr.checklist_template / hr.checklist /
-- hr.checklist_task (003_hr.sql "-- P2"); this migration completes them.
--   * hr.checklist_template  + code, name_en, description, employee_category_code (nhóm nhân viên; NULL = all),
--                              at most one ACTIVE template per event type x legal entity x employee category.
--                              task_definitions (jsonb array) is validated by the service: title, ownerRole
--                              (HR | MANAGER | EMPLOYEE | a Core role code such as IT / FINANCE / ADMIN), dueOffsetDays
--                              (relative to the anchor date: hire date, last working date, transfer date), mandatory,
--                              requiresAttachment, category (GENERAL | CLEARANCE | ASSET | DOCUMENT | ACCESS | TRAINING).
--   * hr.checklist           + legal_entity_id, source_ref_id (separation / assignment line), anchor_date, title,
--                              completed_at, cancel_reason. One OPEN checklist per employment x event type x source.
--   * hr.checklist_task      + description, category, due_offset_days, note, waive_reason, last_reminded_on.
-- The shells are empty P2 tables (no reads in P1), so the indexes are built in the transaction (as V202612201010).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.checklist_template
  ADD COLUMN IF NOT EXISTS code                   text,
  ADD COLUMN IF NOT EXISTS name_en                text,
  ADD COLUMN IF NOT EXISTS description            text,
  ADD COLUMN IF NOT EXISTS employee_category_code text;

ALTER TABLE hr.checklist
  ADD COLUMN IF NOT EXISTS legal_entity_id uuid,
  ADD COLUMN IF NOT EXISTS source_ref_id   uuid,
  ADD COLUMN IF NOT EXISTS anchor_date     date,
  ADD COLUMN IF NOT EXISTS title           text,
  ADD COLUMN IF NOT EXISTS completed_at    timestamptz,
  ADD COLUMN IF NOT EXISTS cancel_reason   text;

ALTER TABLE hr.checklist_task
  ADD COLUMN IF NOT EXISTS description      text,
  ADD COLUMN IF NOT EXISTS category         text,
  ADD COLUMN IF NOT EXISTS due_offset_days  int,
  ADD COLUMN IF NOT EXISTS note             text,
  ADD COLUMN IF NOT EXISTS waive_reason     text,
  ADD COLUMN IF NOT EXISTS last_reminded_on date;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.checklist_template'::regclass
                    AND conname = 'checklist_template_code_ck') THEN
    ALTER TABLE hr.checklist_template ADD CONSTRAINT checklist_template_code_ck
      CHECK (code IS NULL OR code ~ '^[A-Z][A-Z0-9_]{1,39}$') NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.checklist_template'::regclass
                    AND conname = 'checklist_template_name_ck') THEN
    ALTER TABLE hr.checklist_template ADD CONSTRAINT checklist_template_name_ck
      CHECK (length(btrim(name)) BETWEEN 1 AND 200 AND (description IS NULL OR length(description) <= 2000)) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.checklist_task'::regclass
                    AND conname = 'checklist_task_category_ck') THEN
    ALTER TABLE hr.checklist_task ADD CONSTRAINT checklist_task_category_ck
      CHECK (category IS NULL OR category IN ('GENERAL','CLEARANCE','ASSET','DOCUMENT','ACCESS','TRAINING')) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.checklist_task'::regclass
                    AND conname = 'checklist_task_waive_ck') THEN
    -- a waived task keeps its reason; a done task that needs a file has one
    ALTER TABLE hr.checklist_task ADD CONSTRAINT checklist_task_waive_ck
      CHECK ((status <> 'WAIVED' OR waive_reason IS NOT NULL)
         AND (status <> 'DONE' OR NOT requires_attachment OR document_id IS NOT NULL)) NOT VALID;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid = 'hr.checklist'::regclass
                    AND conname = 'checklist_cancel_ck') THEN
    ALTER TABLE hr.checklist ADD CONSTRAINT checklist_cancel_ck
      CHECK ((status <> 'CANCELLED' OR cancel_reason IS NOT NULL)
         AND (status <> 'COMPLETED' OR completed_at IS NOT NULL)) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.checklist_template VALIDATE CONSTRAINT checklist_template_code_ck;
ALTER TABLE hr.checklist_template VALIDATE CONSTRAINT checklist_template_name_ck;
ALTER TABLE hr.checklist_task VALIDATE CONSTRAINT checklist_task_category_ck;
ALTER TABLE hr.checklist_task VALIDATE CONSTRAINT checklist_task_waive_ck;
ALTER TABLE hr.checklist VALIDATE CONSTRAINT checklist_cancel_ck;

-- one active template per event type x legal entity x employee category (NULL = any)
CREATE UNIQUE INDEX IF NOT EXISTS checklist_template_active_uq ON hr.checklist_template
  (tenant_id, event_type, coalesce(legal_entity_id, '00000000-0000-0000-0000-000000000000'::uuid),
   coalesce(employee_category_code, ''))
  WHERE is_active;
CREATE UNIQUE INDEX IF NOT EXISTS checklist_template_code_uq ON hr.checklist_template (tenant_id, code)
  WHERE code IS NOT NULL;
-- one OPEN checklist per employment x event x source (separation, assignment line); NULL source = the hire
CREATE UNIQUE INDEX IF NOT EXISTS checklist_open_uq ON hr.checklist
  (tenant_id, employment_id, event_type, coalesce(source_ref_id, '00000000-0000-0000-0000-000000000000'::uuid))
  WHERE status = 'OPEN';
CREATE INDEX IF NOT EXISTS checklist_employment_ix ON hr.checklist (tenant_id, employment_id);
CREATE INDEX IF NOT EXISTS checklist_task_open_due_ix ON hr.checklist_task (tenant_id, due_date)
  WHERE status = 'OPEN';
CREATE INDEX IF NOT EXISTS checklist_task_owner_ix ON hr.checklist_task (tenant_id, owner_user_id)
  WHERE owner_user_id IS NOT NULL;

COMMENT ON TABLE hr.checklist_template IS
  'Checklist templates per event (ONBOARDING / OFFBOARDING / TRANSFER), legal entity and employee category (BR-PPL-060).';
COMMENT ON COLUMN hr.checklist_template.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_template.id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_template.legal_entity_id IS 'pii:P0 -> core.legal_entity (soft); NULL = every legal entity';
COMMENT ON COLUMN hr.checklist_template.event_type IS 'pii:P0 ONBOARDING | OFFBOARDING | TRANSFER';
COMMENT ON COLUMN hr.checklist_template.name IS 'pii:P0 template name (vi)';
COMMENT ON COLUMN hr.checklist_template.task_definitions IS 'pii:P0 task definitions (title, owner role, due offset, mandatory, attachment, category)';
COMMENT ON COLUMN hr.checklist_template.is_active IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_template.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_template.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist_template.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_template.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist_template.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.checklist_template.code IS 'pii:P0 template code';
COMMENT ON COLUMN hr.checklist_template.name_en IS 'pii:P0 template name (en)';
COMMENT ON COLUMN hr.checklist_template.description IS 'pii:P0 description';
COMMENT ON COLUMN hr.checklist_template.employee_category_code IS 'pii:P0 employee category (Core catalogue) the template applies to; NULL = all';

COMMENT ON TABLE hr.checklist IS 'Checklist of one employee and event, instantiated from a template (BR-PPL-060/062/063).';
COMMENT ON COLUMN hr.checklist.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist.id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.checklist.template_id IS 'pii:P0 template it was built from; NULL = ad hoc';
COMMENT ON COLUMN hr.checklist.event_type IS 'pii:P0';
COMMENT ON COLUMN hr.checklist.separation_id IS 'pii:P1 separation of an OFFBOARDING checklist';
COMMENT ON COLUMN hr.checklist.status IS 'pii:P0 OPEN | COMPLETED | CANCELLED';
COMMENT ON COLUMN hr.checklist.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.checklist.legal_entity_id IS 'pii:P0 legal entity of the employment (soft)';
COMMENT ON COLUMN hr.checklist.source_ref_id IS 'pii:P0 source record: separation (OFFBOARDING) or assignment key (TRANSFER); NULL for the hire';
COMMENT ON COLUMN hr.checklist.anchor_date IS 'pii:P1 date the due offsets count from (hire date, last working date, transfer date)';
COMMENT ON COLUMN hr.checklist.title IS 'pii:P0 checklist title (template name)';
COMMENT ON COLUMN hr.checklist.completed_at IS 'pii:P0 when every mandatory task was done or waived';
COMMENT ON COLUMN hr.checklist.cancel_reason IS 'pii:P1 why the checklist was cancelled (hire cancelled, separation withdrawn ...)';

COMMENT ON TABLE hr.checklist_task IS 'Task of a checklist (BR-PPL-060/062/063).';
COMMENT ON COLUMN hr.checklist_task.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.checklist_id IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.seq IS 'pii:P0 order in the checklist';
COMMENT ON COLUMN hr.checklist_task.title IS 'pii:P0 task title';
COMMENT ON COLUMN hr.checklist_task.owner_role_code IS 'pii:P0 owner: HR | MANAGER | EMPLOYEE | a Core role code';
COMMENT ON COLUMN hr.checklist_task.owner_user_id IS 'pii:P1 named owner (core.user_account, soft)';
COMMENT ON COLUMN hr.checklist_task.due_date IS 'pii:P0 due date (anchor + offset)';
COMMENT ON COLUMN hr.checklist_task.is_mandatory IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.requires_attachment IS 'pii:P0 completing needs a document';
COMMENT ON COLUMN hr.checklist_task.document_id IS 'pii:P1 -> core.document (soft) evidence of completion';
COMMENT ON COLUMN hr.checklist_task.status IS 'pii:P0 OPEN | DONE | WAIVED | CANCELLED';
COMMENT ON COLUMN hr.checklist_task.completed_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.completed_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist_task.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist_task.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.checklist_task.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.checklist_task.version IS 'pii:P0 optimistic lock';
COMMENT ON COLUMN hr.checklist_task.description IS 'pii:P0 task instructions';
COMMENT ON COLUMN hr.checklist_task.category IS 'pii:P0 GENERAL | CLEARANCE (department sign-off) | ASSET | DOCUMENT | ACCESS | TRAINING';
COMMENT ON COLUMN hr.checklist_task.due_offset_days IS 'pii:P0 offset from the anchor date in the template';
COMMENT ON COLUMN hr.checklist_task.note IS 'pii:P1 completion note';
COMMENT ON COLUMN hr.checklist_task.waive_reason IS 'pii:P1 why the task was waived';
COMMENT ON COLUMN hr.checklist_task.last_reminded_on IS 'pii:P0 last reminder day (one reminder per task and day)';
