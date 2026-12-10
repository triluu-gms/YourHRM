-- hr: number trail of a re-issued decision (BR-PPL-130, US-PPL-057 "hủy/ban hành lại vẫn giữ dấu vết số";
-- AC audit 2026-12-10). The cancelled decision keeps its number; the replacement now records which decision it
-- replaces, so either one leads to the other. Expand only: nullable column, decisions re-issued before have no link.
SET lock_timeout = '3s';

ALTER TABLE hr.decision ADD COLUMN IF NOT EXISTS replaces_decision_id uuid;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.decision'::regclass AND conname = 'decision_replaces_fk') THEN
    ALTER TABLE hr.decision ADD CONSTRAINT decision_replaces_fk
      FOREIGN KEY (tenant_id, replaces_decision_id) REFERENCES hr.decision (tenant_id, id) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.decision VALIDATE CONSTRAINT decision_replaces_fk;

CREATE INDEX IF NOT EXISTS decision_replaces_ix ON hr.decision (tenant_id, replaces_decision_id)
  WHERE replaces_decision_id IS NOT NULL;

COMMENT ON COLUMN hr.decision.replaces_decision_id IS
  'pii:P0 the CANCELLED decision this one re-issues (DecisionRegister.reissue, US-PPL-057); null for a first issue';
