-- hr (People P2, Dev1, BR-PPL-036): a hand-made mass change belongs to one legal entity (its approval is resolved in
-- that legal entity's scope and every individual decision is numbered there); a reorg run (BR-PPL-039) may span
-- several, so the column stays nullable for kind REORG. Expand only.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.mass_change_batch ADD COLUMN legal_entity_id uuid;

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint
                  WHERE conrelid = 'hr.mass_change_batch'::regclass AND conname = 'mass_change_batch_le_ck') THEN
    ALTER TABLE hr.mass_change_batch ADD CONSTRAINT mass_change_batch_le_ck
      CHECK (kind = 'REORG' OR legal_entity_id IS NOT NULL) NOT VALID;
  END IF;
END $$;
ALTER TABLE hr.mass_change_batch VALIDATE CONSTRAINT mass_change_batch_le_ck;

COMMENT ON COLUMN hr.mass_change_batch.legal_entity_id IS
  'pii:P0 -> core.legal_entity (soft): employer of every employee of a MASS_CHANGE batch (null for REORG)';
