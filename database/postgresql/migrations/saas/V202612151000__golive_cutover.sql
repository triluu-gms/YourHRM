-- saas: go-live onboarding with opening balances (EP-SAAS-09, P9; BR-SAAS-069..073, 088, 089; ADR-0037, DESIGN §13).
-- The import engine, staging and per-job reconciliation stay Core's (core.import_*); the owner modules commit their
-- templates. What had no table (SKILL "No table exists ... cut-over plan and lock (BR-SAAS-088)"):
--   * golive_cutover             one plan per legal entity: go-live month, balances as at the end of the previous month,
--                                tax-year start, OPEN / LOCKED, the regular run whose approval locked it
--   * golive_control_total       the customer's control totals (legacy final payroll, VSS C12-TS, 05/KK, leave report)
--   * golive_difference_note     the explanation of a reconciliation difference
--   * golive_reconciliation_run  a frozen reconciliation of the plan, signed off by HR/C&B AND finance (two people)
--   * golive_adjustment_batch/_line   audited corrections after the lock, approved by a second person
--   * golive_comparison_note     a note on a difference of the one-month payroll comparison (BR-SAAS-073)
-- legal_entity_id / run ids are soft references (no cross-schema FK). Row audit: core/V202612151005.
SET lock_timeout = '3s';

CREATE TABLE saas.golive_cutover (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  legal_entity_id      uuid NOT NULL,                     -- -> core.legal_entity (soft)
  legal_entity_code    text NOT NULL,                     -- snapshot of the code when planned
  go_live_month        date NOT NULL,                     -- first day of the first month YourHRM pays (G)
  cutoff_date          date NOT NULL,                     -- opening balances are "as at" this day = G - 1 day
  tax_year_start       date NOT NULL,                     -- 1 January of G's year (VN PIT year = calendar year)
  status               text NOT NULL DEFAULT 'OPEN',
  skipped_steps        text[] NOT NULL DEFAULT '{}',      -- optional load steps the customer has no data for
  comparison_tolerance numeric(19,4) NOT NULL DEFAULT 0,  -- per element and employee, VND [high-uncertainty]
  note                 text,
  locked_at            timestamptz,
  locked_by_run_id     uuid,                              -- -> pay.payroll_run (soft): first approved REGULAR run
  locked_by_run_no     text,
  locked_period_month  date,
  lock_event_id        uuid,                              -- the pay.PayrollRunStatusChanged that locked it
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT golive_cutover_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_cutover_le_uq UNIQUE (tenant_id, legal_entity_id),
  CONSTRAINT golive_cutover_month_ck CHECK (extract(day FROM go_live_month) = 1),
  CONSTRAINT golive_cutover_cutoff_ck CHECK (cutoff_date = go_live_month - 1),
  CONSTRAINT golive_cutover_tax_year_ck CHECK (tax_year_start = date_trunc('year', go_live_month)::date),
  CONSTRAINT golive_cutover_status_ck CHECK (status IN ('OPEN','LOCKED')),
  CONSTRAINT golive_cutover_lock_ck CHECK ((status = 'LOCKED') = (locked_at IS NOT NULL)
                                           AND (status <> 'LOCKED' OR locked_by_run_id IS NOT NULL)),
  CONSTRAINT golive_cutover_skip_ck CHECK (skipped_steps <@ ARRAY['SALARY_HISTORY','SI_HISTORY','LEAVE','LOAN']::text[]),
  CONSTRAINT golive_cutover_tolerance_ck CHECK (comparison_tolerance >= 0)
);
COMMENT ON TABLE saas.golive_cutover IS
  'Go-live cut-over plan and opening-balance lock per legal entity (BR-SAAS-088, US-SAAS-060/067).';
COMMENT ON COLUMN saas.golive_cutover.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.legal_entity_code IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.go_live_month IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.cutoff_date IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.tax_year_start IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.status IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.skipped_steps IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.comparison_tolerance IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.note IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.locked_at IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.locked_by_run_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.locked_by_run_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.locked_period_month IS 'pii:P1';
COMMENT ON COLUMN saas.golive_cutover.lock_event_id IS 'pii:P1';

-- A locked plan never reopens and its dates never move (BR-SAAS-088: no silent change of the PIT/SI history).
CREATE OR REPLACE FUNCTION saas.tg_golive_cutover_lock_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'the go-live cut-over of legal entity % is locked', OLD.legal_entity_id
      USING ERRCODE = 'check_violation';
  END IF;
  IF OLD.status = 'LOCKED' AND (NEW.status <> 'LOCKED' OR NEW.go_live_month <> OLD.go_live_month
      OR NEW.legal_entity_id <> OLD.legal_entity_id OR NEW.locked_by_run_id IS DISTINCT FROM OLD.locked_by_run_id
      OR NEW.locked_at IS DISTINCT FROM OLD.locked_at) THEN
    RAISE EXCEPTION 'the go-live cut-over of legal entity % is locked', OLD.legal_entity_id
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_lock_guard BEFORE UPDATE ON saas.golive_cutover
  FOR EACH ROW EXECUTE FUNCTION saas.tg_golive_cutover_lock_guard();
CREATE TRIGGER trg_lock_guard_delete BEFORE DELETE ON saas.golive_cutover
  FOR EACH ROW WHEN (OLD.status = 'LOCKED') EXECUTE FUNCTION saas.tg_golive_cutover_lock_guard();

CREATE TABLE saas.golive_control_total (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  cutover_id       uuid NOT NULL,
  legal_entity_id  uuid NOT NULL,                         -- soft core (denormalised for audit)
  source           text NOT NULL,                         -- where the customer took the figure from
  metric           text NOT NULL,                         -- a reconciliation check code, e.g. YTD_GROSS, HEADCOUNT
  grain_key        text NOT NULL DEFAULT 'ALL',           -- the check's grain, e.g. 'ALL', '2026-03', an employee no
  value            numeric(24,4) NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT golive_control_total_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_control_total_cutover_fk FOREIGN KEY (tenant_id, cutover_id)
    REFERENCES saas.golive_cutover (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT golive_control_total_uq UNIQUE (tenant_id, cutover_id, metric, grain_key),
  CONSTRAINT golive_control_total_source_ck CHECK (source IN ('LEGACY_PAYROLL','VSS_C12','PIT_05KK','LEAVE_REPORT',
                                                               'LOAN_REGISTER','OTHER')),
  CONSTRAINT golive_control_total_metric_ck CHECK (metric ~ '^[A-Z][A-Z0-9_]{1,39}$'),
  CONSTRAINT golive_control_total_grain_ck CHECK (btrim(grain_key) <> '' AND length(grain_key) <= 120)
);
COMMENT ON TABLE saas.golive_control_total IS
  'Customer control totals for the go-live reconciliation (BR-SAAS-072, US-SAAS-064), per LE and optionally per employee.';
COMMENT ON COLUMN saas.golive_control_total.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_control_total.source IS 'pii:P1';
COMMENT ON COLUMN saas.golive_control_total.metric IS 'pii:P1';
COMMENT ON COLUMN saas.golive_control_total.grain_key IS 'pii:P1 may name an employee number';
COMMENT ON COLUMN saas.golive_control_total.value IS 'pii:P2 aggregate or per-employee amount (X-01, not encrypted)';

CREATE TABLE saas.golive_difference_note (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  cutover_id       uuid NOT NULL,
  legal_entity_id  uuid NOT NULL,
  check_code       text NOT NULL,
  grain_key        text NOT NULL,
  explanation      text NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid NOT NULL,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT golive_difference_note_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_difference_note_cutover_fk FOREIGN KEY (tenant_id, cutover_id)
    REFERENCES saas.golive_cutover (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT golive_difference_note_uq UNIQUE (tenant_id, cutover_id, check_code, grain_key),
  CONSTRAINT golive_difference_note_text_ck CHECK (btrim(explanation) <> '')
);
COMMENT ON TABLE saas.golive_difference_note IS
  'Why a go-live reconciliation difference is accepted (BR-SAAS-072, US-SAAS-065): gate = no unexplained difference.';
COMMENT ON COLUMN saas.golive_difference_note.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_difference_note.check_code IS 'pii:P1';
COMMENT ON COLUMN saas.golive_difference_note.grain_key IS 'pii:P1 may name an employee number';
COMMENT ON COLUMN saas.golive_difference_note.explanation IS 'pii:P2 free text about pay figures';

CREATE TABLE saas.golive_reconciliation_run (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  cutover_id         uuid NOT NULL,
  legal_entity_id    uuid NOT NULL,
  run_no             int NOT NULL,                        -- 1, 2, ... per plan
  lines              jsonb NOT NULL,                      -- the frozen report: checks, values, statuses, blockers
  lines_sha256       text NOT NULL,                       -- what a signature signs
  line_count         int NOT NULL,
  difference_count   int NOT NULL,
  unexplained_count  int NOT NULL,
  blocker_count      int NOT NULL,                        -- missing pre-go-live months (BR-089), open load steps ...
  status             text NOT NULL DEFAULT 'PENDING',
  hr_signed_by       uuid,                                -- HR / C&B lead of the customer
  hr_signed_at       timestamptz,
  finance_signed_by  uuid,                                -- finance lead of the customer
  finance_signed_at  timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  CONSTRAINT golive_reconciliation_run_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_reconciliation_run_cutover_fk FOREIGN KEY (tenant_id, cutover_id)
    REFERENCES saas.golive_cutover (tenant_id, id),
  CONSTRAINT golive_reconciliation_run_no_uq UNIQUE (tenant_id, cutover_id, run_no),
  CONSTRAINT golive_reconciliation_run_status_ck CHECK (status IN ('PENDING','SIGNED','SUPERSEDED')),
  CONSTRAINT golive_reconciliation_run_counts_ck CHECK (line_count >= 0 AND difference_count >= 0
                                                        AND unexplained_count BETWEEN 0 AND difference_count
                                                        AND blocker_count >= 0),
  CONSTRAINT golive_reconciliation_run_hr_ck CHECK ((hr_signed_by IS NULL) = (hr_signed_at IS NULL)),
  CONSTRAINT golive_reconciliation_run_fin_ck CHECK ((finance_signed_by IS NULL) = (finance_signed_at IS NULL)),
  -- BR-SAAS-072 / US-SAAS-066: HR/C&B and finance sign, and they are two different people
  CONSTRAINT golive_reconciliation_run_two_people_ck CHECK (hr_signed_by IS NULL OR finance_signed_by IS NULL
                                                            OR hr_signed_by <> finance_signed_by),
  -- a signature needs a clean report; SIGNED needs both signatures
  CONSTRAINT golive_reconciliation_run_clean_ck CHECK ((hr_signed_by IS NULL AND finance_signed_by IS NULL)
                                                       OR (unexplained_count = 0 AND blocker_count = 0)),
  CONSTRAINT golive_reconciliation_run_signed_ck CHECK (status <> 'SIGNED'
                                                        OR (hr_signed_by IS NOT NULL AND finance_signed_by IS NOT NULL))
);
CREATE UNIQUE INDEX golive_reconciliation_run_signed_ix ON saas.golive_reconciliation_run (tenant_id, cutover_id)
  WHERE status = 'SIGNED';
COMMENT ON TABLE saas.golive_reconciliation_run IS
  'Frozen go-live reconciliation of a legal entity and its two-person sign-off (BR-SAAS-072/088, US-SAAS-065/066).';
COMMENT ON COLUMN saas.golive_reconciliation_run.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.run_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.lines IS 'pii:P2 aggregates and per-employee amounts, no P3';
COMMENT ON COLUMN saas.golive_reconciliation_run.lines_sha256 IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.line_count IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.difference_count IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.unexplained_count IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.blocker_count IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.status IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.hr_signed_by IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.hr_signed_at IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.finance_signed_by IS 'pii:P1';
COMMENT ON COLUMN saas.golive_reconciliation_run.finance_signed_at IS 'pii:P1';

CREATE TABLE saas.golive_adjustment_batch (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  cutover_id       uuid NOT NULL,
  legal_entity_id  uuid NOT NULL,
  batch_no         text NOT NULL,
  reason           text NOT NULL,
  status           text NOT NULL DEFAULT 'DRAFT',
  requested_by     uuid NOT NULL,
  submitted_at     timestamptz,
  decided_by       uuid,
  decided_at       timestamptz,
  decision_note    text,
  applied_ledgers  text[] NOT NULL DEFAULT '{}',
  applied_at       timestamptz,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  version          int NOT NULL DEFAULT 0,
  CONSTRAINT golive_adjustment_batch_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_adjustment_batch_cutover_fk FOREIGN KEY (tenant_id, cutover_id)
    REFERENCES saas.golive_cutover (tenant_id, id),
  CONSTRAINT golive_adjustment_batch_no_uq UNIQUE (tenant_id, batch_no),
  CONSTRAINT golive_adjustment_batch_status_ck CHECK (status IN ('DRAFT','SUBMITTED','APPROVED','REJECTED','APPLIED')),
  CONSTRAINT golive_adjustment_batch_reason_ck CHECK (btrim(reason) <> ''),
  -- four eyes: the requester never decides their own batch
  CONSTRAINT golive_adjustment_batch_four_eyes_ck CHECK (decided_by IS NULL OR decided_by <> requested_by),
  CONSTRAINT golive_adjustment_batch_decided_ck CHECK (status IN ('DRAFT','SUBMITTED')
                                                       OR (decided_by IS NOT NULL AND decided_at IS NOT NULL)),
  CONSTRAINT golive_adjustment_batch_applied_ck CHECK ((status = 'APPLIED') = (applied_at IS NOT NULL))
);
COMMENT ON TABLE saas.golive_adjustment_batch IS
  'Audited correction of locked opening balances (BR-SAAS-088, US-SAAS-068); applied by the owner module on approval.';
COMMENT ON COLUMN saas.golive_adjustment_batch.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.batch_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.reason IS 'pii:P2 free text about pay figures';
COMMENT ON COLUMN saas.golive_adjustment_batch.status IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.requested_by IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.submitted_at IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.decided_by IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.decided_at IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.decision_note IS 'pii:P2 free text';
COMMENT ON COLUMN saas.golive_adjustment_batch.applied_ledgers IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_batch.applied_at IS 'pii:P1';

CREATE TABLE saas.golive_adjustment_line (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  batch_id         uuid NOT NULL,
  line_no          int NOT NULL,
  ledger           text NOT NULL,                         -- YTD (pay.ytd_balance); SI, LEAVE, LOAN later
  employee_no      text NOT NULL,
  balance_month    date NOT NULL,
  code             text NOT NULL,                         -- ledger code, e.g. TAXABLE, PIT_WITHHELD
  delta            numeric(19,4) NOT NULL,
  note             text,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid,
  CONSTRAINT golive_adjustment_line_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_adjustment_line_batch_fk FOREIGN KEY (tenant_id, batch_id)
    REFERENCES saas.golive_adjustment_batch (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT golive_adjustment_line_no_uq UNIQUE (tenant_id, batch_id, line_no),
  CONSTRAINT golive_adjustment_line_ledger_ck CHECK (ledger IN ('YTD','SI','LEAVE','LOAN')),
  CONSTRAINT golive_adjustment_line_code_ck CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
  CONSTRAINT golive_adjustment_line_month_ck CHECK (extract(day FROM balance_month) = 1),
  CONSTRAINT golive_adjustment_line_delta_ck CHECK (delta <> 0)
);
COMMENT ON COLUMN saas.golive_adjustment_line.ledger IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_line.line_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_line.employee_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_line.balance_month IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_line.code IS 'pii:P1';
COMMENT ON COLUMN saas.golive_adjustment_line.delta IS 'pii:P2 amount (X-01, not encrypted)';
COMMENT ON COLUMN saas.golive_adjustment_line.note IS 'pii:P2 free text';

CREATE TABLE saas.golive_comparison_note (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  cutover_id       uuid NOT NULL,
  legal_entity_id  uuid NOT NULL,
  run_id           uuid NOT NULL,                         -- -> pay.payroll_run (soft), a COMPARISON run
  employee_no      text NOT NULL,
  element_code     text NOT NULL,
  note             text NOT NULL,
  created_at       timestamptz NOT NULL DEFAULT now(),
  created_by       uuid NOT NULL,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT golive_comparison_note_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT golive_comparison_note_cutover_fk FOREIGN KEY (tenant_id, cutover_id)
    REFERENCES saas.golive_cutover (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT golive_comparison_note_uq UNIQUE (tenant_id, run_id, employee_no, element_code),
  CONSTRAINT golive_comparison_note_text_ck CHECK (btrim(note) <> '')
);
COMMENT ON COLUMN saas.golive_comparison_note.legal_entity_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_comparison_note.run_id IS 'pii:P1';
COMMENT ON COLUMN saas.golive_comparison_note.employee_no IS 'pii:P1';
COMMENT ON COLUMN saas.golive_comparison_note.element_code IS 'pii:P1';
COMMENT ON COLUMN saas.golive_comparison_note.note IS 'pii:P2 free text about pay figures';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.golive_cutover','saas.golive_control_total','saas.golive_difference_note',
                           'saas.golive_reconciliation_run','saas.golive_adjustment_batch',
                           'saas.golive_adjustment_line','saas.golive_comparison_note']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    EXECUTE format('CREATE POLICY platform_all ON %s FOR ALL TO yhrm_platform USING (true) WITH CHECK (true)', t);
  END LOOP;
END $$;

CALL sys.attach_touch_trigger('saas.golive_cutover');
CALL sys.attach_touch_trigger('saas.golive_control_total');
CALL sys.attach_touch_trigger('saas.golive_difference_note');
CALL sys.attach_touch_trigger('saas.golive_reconciliation_run');
CALL sys.attach_touch_trigger('saas.golive_adjustment_batch');
CALL sys.attach_touch_trigger('saas.golive_comparison_note');

GRANT SELECT, INSERT, UPDATE ON saas.golive_cutover, saas.golive_reconciliation_run, saas.golive_adjustment_batch
  TO yhrm_app_saas;
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.golive_control_total, saas.golive_difference_note,
  saas.golive_adjustment_line, saas.golive_comparison_note TO yhrm_app_saas;
GRANT SELECT ON saas.golive_cutover, saas.golive_control_total, saas.golive_difference_note,
  saas.golive_reconciliation_run, saas.golive_adjustment_batch, saas.golive_adjustment_line,
  saas.golive_comparison_note TO yhrm_platform;
