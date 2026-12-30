-- pay: the scope and mode of a payroll run (BR-PAY-073, Payroll phase 2, Dev2).
--
--   * pay.run_scope  one row per run created with an explicit scope: who it calculates (FULL pay group, a SUBSET
--                    chosen by a filter, or a SINGLE employment) and whether it is LIVE or a SIMULATION.
--                    A REGULAR / COMPARISON subset keeps its filter here (payroll_run.population_filter stays reserved
--                    for OFFCYCLE / BONUS / CORRECTION, payroll_run_population_ck); for those run types the filter
--                    is the run's own population_filter and this row only carries the kind and the mode.
--                    A run without a row is FULL and LIVE (every P1 run).
--   * A SIMULATION run is calculated like any run but never posts: no PIT withholding rows, no retro claim, no
--     status events, always PROVISIONAL, and pay.tg_run_scope_simulation_guard refuses SUBMITTED on it, so it can
--     never be approved, paid, put in a bank file / GL / payslip, or move a year-to-date or SI balance.
-- Expand only: one new table and one new trigger on pay.payroll_run (status -> SUBMITTED only).
SET lock_timeout = '3s';
SET statement_timeout = '30s';

CREATE TABLE pay.run_scope (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  run_id             uuid NOT NULL,
  scope_kind         text NOT NULL,                         -- FULL | SUBSET | SINGLE
  run_mode           text NOT NULL,                         -- LIVE | SIMULATION
  population_filter  jsonb,                                 -- REGULAR / COMPARISON subset (PopulationFilter form)
  note               text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT run_scope_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT run_scope_run_uq UNIQUE (tenant_id, run_id),
  CONSTRAINT run_scope_run_fk FOREIGN KEY (tenant_id, run_id) REFERENCES pay.payroll_run (tenant_id, id)
    ON DELETE CASCADE,
  CONSTRAINT run_scope_kind_ck CHECK (scope_kind IN ('FULL','SUBSET','SINGLE')),
  CONSTRAINT run_scope_mode_ck CHECK (run_mode IN ('LIVE','SIMULATION')),
  CONSTRAINT run_scope_filter_ck CHECK (population_filter IS NULL OR jsonb_typeof(population_filter) = 'object'),
  CONSTRAINT run_scope_full_ck CHECK (scope_kind <> 'FULL' OR population_filter IS NULL)
);
CREATE INDEX run_scope_simulation_ix ON pay.run_scope (tenant_id, run_id) WHERE run_mode = 'SIMULATION';
COMMENT ON TABLE pay.run_scope IS
  'BR-PAY-073: scope (FULL / SUBSET / SINGLE) and mode (LIVE / SIMULATION) of a payroll run; no row = FULL + LIVE';
COMMENT ON COLUMN pay.run_scope.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN pay.run_scope.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN pay.run_scope.run_id IS 'pii:P0 the payroll run';
COMMENT ON COLUMN pay.run_scope.scope_kind IS 'pii:P0 FULL | SUBSET | SINGLE';
COMMENT ON COLUMN pay.run_scope.run_mode IS 'pii:P0 LIVE | SIMULATION (never submitted, never posted)';
COMMENT ON COLUMN pay.run_scope.population_filter IS 'pii:P1 employment / org unit / category ids and codes';
COMMENT ON COLUMN pay.run_scope.note IS 'pii:P1 free text of the C&B officer';
COMMENT ON COLUMN pay.run_scope.created_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_scope.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.run_scope.updated_at IS 'pii:P0';
COMMENT ON COLUMN pay.run_scope.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN pay.run_scope.version IS 'pii:P0 optimistic lock';

-- a SIMULATION run is never submitted (so never approved, paid or posted)
CREATE OR REPLACE FUNCTION pay.tg_run_scope_simulation_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NEW.status = 'SUBMITTED' AND OLD.status IS DISTINCT FROM NEW.status
     AND EXISTS (SELECT 1 FROM pay.run_scope s
                  WHERE s.tenant_id = NEW.tenant_id AND s.run_id = NEW.id AND s.run_mode = 'SIMULATION') THEN
    RAISE EXCEPTION 'pay.payroll_run %: a SIMULATION run is never submitted (BR-PAY-073)', NEW.id
      USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_run_scope_simulation_guard BEFORE UPDATE OF status ON pay.payroll_run
  FOR EACH ROW EXECUTE FUNCTION pay.tg_run_scope_simulation_guard();

CALL sys.enable_tenant_rls('pay.run_scope'::regclass);
CALL sys.attach_touch_trigger('pay.run_scope'::regclass);
CALL audit.attach_row_audit('pay.run_scope'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON pay.run_scope TO yhrm_app_pay;
