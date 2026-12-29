-- pay: control and status of bank payment files (BR-PAY-112, Dev4 pay-p2).
--   * hash: bank_payment_file.file_sha256 = SHA-256 of the rendered file, set at generation; every download renders
--     the file again and must give the same hash (else 409 and a HASH_MISMATCH control event);
--   * lock: once generated, the content of a file and of its lines cannot change (DB guard below); only the
--     lifecycle (status, approval, sent, cancel) and the bank result of a line (status, bank_ref, reject_reason) do;
--   * regeneration needs a reason while live files exist, and is refused once a file is SENT;
--   * finance approval (GENERATED -> FINANCE_APPROVED, approver <> generator) when the tenant setting asks for it;
--   * status import: the bank's result file (CSV) marks lines PAID / REJECTED; the file becomes CONFIRMED (all paid)
--     or PARTIALLY_REJECTED; each import is kept with its own hash (same file twice = refused) and its rows;
--   * every control step is a pay.bank_file_control_event (append-only).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE pay.bank_file_control_event (
  tenant_id    uuid NOT NULL,
  id           uuid NOT NULL DEFAULT sys.uuid_v7(),
  file_id      uuid NOT NULL,
  run_id       uuid,
  action       text NOT NULL,
  reason       text,
  file_sha256  text,
  details      jsonb NOT NULL DEFAULT '{}',
  actor_id     uuid,
  occurred_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT bank_file_control_event_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT bank_file_control_event_file_fk FOREIGN KEY (tenant_id, file_id)
    REFERENCES pay.bank_payment_file (tenant_id, id),
  CONSTRAINT bank_file_control_event_action_ck CHECK (action IN ('GENERATED','REGENERATED','CANCELLED',
    'FINANCE_APPROVED','SENT','DOWNLOADED','HASH_MISMATCH','STATUS_IMPORTED','CONFIRMED','PARTIALLY_REJECTED'))
);
CREATE INDEX bank_file_control_event_file_ix ON pay.bank_file_control_event (tenant_id, file_id, occurred_at);
CREATE INDEX bank_file_control_event_run_ix ON pay.bank_file_control_event (tenant_id, run_id, occurred_at);
COMMENT ON TABLE pay.bank_file_control_event IS '[P2] BR-PAY-112: control trail of bank payment files (append-only).';
COMMENT ON COLUMN pay.bank_file_control_event.file_id IS 'pii:P1';
COMMENT ON COLUMN pay.bank_file_control_event.run_id IS 'pii:P1';
COMMENT ON COLUMN pay.bank_file_control_event.action IS 'pii:P1';
COMMENT ON COLUMN pay.bank_file_control_event.reason IS 'pii:P1 regeneration reason';
COMMENT ON COLUMN pay.bank_file_control_event.file_sha256 IS 'pii:P1';
COMMENT ON COLUMN pay.bank_file_control_event.details IS 'pii:P1 counts and ids only (no account number, no amount per person)';
COMMENT ON COLUMN pay.bank_file_control_event.actor_id IS 'pii:P1';
COMMENT ON COLUMN pay.bank_file_control_event.occurred_at IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.bank_file_control_event');
GRANT SELECT, INSERT ON pay.bank_file_control_event TO yhrm_app_pay;

CREATE TABLE pay.bank_status_import (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  file_id           uuid NOT NULL,
  source_name       text,
  source_sha256     text NOT NULL,
  row_count         int NOT NULL DEFAULT 0,
  paid_count        int NOT NULL DEFAULT 0,
  rejected_count    int NOT NULL DEFAULT 0,
  unmatched_count   int NOT NULL DEFAULT 0,
  paid_amount       sys.money_amount NOT NULL DEFAULT 0,
  rejected_amount   sys.money_amount NOT NULL DEFAULT 0,
  file_status_after text NOT NULL,
  imported_at       timestamptz NOT NULL DEFAULT now(),
  imported_by       uuid,
  CONSTRAINT bank_status_import_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT bank_status_import_file_fk FOREIGN KEY (tenant_id, file_id) REFERENCES pay.bank_payment_file (tenant_id, id),
  CONSTRAINT bank_status_import_uq UNIQUE (tenant_id, file_id, source_sha256)
);
COMMENT ON TABLE pay.bank_status_import IS '[P2] BR-PAY-112: one import of the bank result file of a payment file.';
COMMENT ON COLUMN pay.bank_status_import.file_id IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.source_name IS 'pii:P1 uploaded file name';
COMMENT ON COLUMN pay.bank_status_import.source_sha256 IS 'pii:P1 SHA-256 of the uploaded result file';
COMMENT ON COLUMN pay.bank_status_import.row_count IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.paid_count IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.rejected_count IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.unmatched_count IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.paid_amount IS 'pii:P2 total, not per person';
COMMENT ON COLUMN pay.bank_status_import.rejected_amount IS 'pii:P2 total, not per person';
COMMENT ON COLUMN pay.bank_status_import.file_status_after IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.imported_at IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import.imported_by IS 'pii:P1';
CALL sys.enable_tenant_rls('pay.bank_status_import');
CALL audit.attach_row_audit('pay.bank_status_import');
GRANT SELECT, INSERT ON pay.bank_status_import TO yhrm_app_pay;

CREATE TABLE pay.bank_status_import_row (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  import_id        uuid NOT NULL,
  row_no           int NOT NULL,
  line_no          int,
  account_no_last4 text,
  amount           sys.money_amount,
  bank_status      text,
  bank_ref         text,
  reject_reason    text,
  match_result     text NOT NULL,
  line_id          uuid,
  CONSTRAINT bank_status_import_row_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT bank_status_import_row_import_fk FOREIGN KEY (tenant_id, import_id)
    REFERENCES pay.bank_status_import (tenant_id, id),
  CONSTRAINT bank_status_import_row_uq UNIQUE (tenant_id, import_id, row_no),
  CONSTRAINT bank_status_import_row_match_ck CHECK (match_result IN ('PAID','REJECTED','UNMATCHED','AMOUNT_MISMATCH',
    'ALREADY_FINAL','INVALID'))
);
COMMENT ON TABLE pay.bank_status_import_row IS '[P2] BR-PAY-112: rows of an imported bank result file.';
COMMENT ON COLUMN pay.bank_status_import_row.import_id IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import_row.row_no IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import_row.line_no IS 'pii:P1 line number of the payment file';
COMMENT ON COLUMN pay.bank_status_import_row.account_no_last4 IS 'pii:P1 last 4 digits only';
COMMENT ON COLUMN pay.bank_status_import_row.amount IS 'pii:P2 not encrypted (X-01)';
COMMENT ON COLUMN pay.bank_status_import_row.bank_status IS 'pii:P1 status text of the bank';
COMMENT ON COLUMN pay.bank_status_import_row.bank_ref IS 'pii:P1 bank transaction reference';
COMMENT ON COLUMN pay.bank_status_import_row.reject_reason IS 'pii:P1';
COMMENT ON COLUMN pay.bank_status_import_row.match_result IS
  'pii:P1 PAID | REJECTED | UNMATCHED | AMOUNT_MISMATCH | ALREADY_FINAL | INVALID';
COMMENT ON COLUMN pay.bank_status_import_row.line_id IS 'pii:P1 matched bank_payment_line';
CALL sys.enable_tenant_rls('pay.bank_status_import_row');
GRANT SELECT, INSERT ON pay.bank_status_import_row TO yhrm_app_pay;

-- lock: the content of a generated file and of its lines never changes (BR-PAY-112)
CREATE OR REPLACE FUNCTION pay.tg_bank_payment_lock()
RETURNS trigger LANGUAGE plpgsql
AS $$
DECLARE
  allowed text[];
BEGIN
  IF TG_TABLE_NAME = 'bank_payment_file' THEN
    allowed := ARRAY['status','finance_approved_by','finance_approved_at','sent_at','sent_by','cancelled_at',
                     'generation_count','file_document_id','updated_at','updated_by','version'];
    -- the hash is written once, right after the file is rendered
    IF OLD.file_sha256 IS NULL THEN
      allowed := array_append(allowed, 'file_sha256');
    END IF;
  ELSE
    -- account_no_enc / subject_key_version may be re-sealed by a key rotation (same plaintext)
    allowed := ARRAY['status','bank_ref','reject_reason','status_import_id','account_no_enc','subject_key_version',
                     'updated_at','updated_by','version'];
  END IF;
  IF (to_jsonb(NEW) - allowed) IS DISTINCT FROM (to_jsonb(OLD) - allowed) THEN
    RAISE EXCEPTION 'pay.%: a generated bank payment file is locked (BR-PAY-112)', TG_TABLE_NAME
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS trg_bank_payment_lock ON pay.bank_payment_file;
CREATE TRIGGER trg_bank_payment_lock BEFORE UPDATE ON pay.bank_payment_file
  FOR EACH ROW EXECUTE FUNCTION pay.tg_bank_payment_lock();
DROP TRIGGER IF EXISTS trg_bank_payment_lock ON pay.bank_payment_line;
CREATE TRIGGER trg_bank_payment_lock BEFORE UPDATE ON pay.bank_payment_line
  FOR EACH ROW EXECUTE FUNCTION pay.tg_bank_payment_lock();

ALTER TABLE pay.bank_payment_line ADD COLUMN status_import_id uuid;
COMMENT ON COLUMN pay.bank_payment_line.status_import_id IS 'pii:P1 the status import that set PAID / REJECTED (P2)';
