-- saas: automated dunning (BR-SAAS-017, BRD P5; automation is Phase 2). One row per dunning step taken for a
-- tenant's oldest unpaid invoice, so the nightly job acts once per step and the back-office sees the history.
-- Suspension uses the tenant state machine (SUSPENDED + READ_ONLY / LOCKED); payment reactivates (BR-SAAS-016).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.dunning_event (
  tenant_id      uuid        NOT NULL,
  id             uuid        NOT NULL DEFAULT sys.uuid_v7(),
  invoice_id     uuid        NOT NULL,                    -- oldest unpaid invoice when the step was taken
  step_day       int         NOT NULL,                    -- days after its due date
  action         text        NOT NULL,
  days_overdue   int         NOT NULL,
  outcome        text        NOT NULL,
  detail         text,
  occurred_at    timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT dunning_event_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT dunning_event_uq UNIQUE (tenant_id, invoice_id, step_day),
  CONSTRAINT dunning_event_invoice_fk FOREIGN KEY (tenant_id, invoice_id) REFERENCES saas.invoice (tenant_id, id),
  CONSTRAINT dunning_event_action_ck CHECK (action IN ('REMIND', 'SUSPEND_READ_ONLY', 'SUSPEND_LOCKED', 'REACTIVATE')),
  CONSTRAINT dunning_event_outcome_ck CHECK (outcome IN ('DONE', 'SKIPPED', 'FAILED'))
);
COMMENT ON TABLE saas.dunning_event IS
  '[T] Dunning steps taken (BR-SAAS-017): reminder e-mails, read-only / locked suspension, reactivation on payment.';
COMMENT ON COLUMN saas.dunning_event.invoice_id IS 'pii:P0';
COMMENT ON COLUMN saas.dunning_event.step_day IS 'pii:P0 D+n of the step (0 for a reactivation)';
COMMENT ON COLUMN saas.dunning_event.action IS 'pii:P0 REMIND | SUSPEND_READ_ONLY | SUSPEND_LOCKED | REACTIVATE';
COMMENT ON COLUMN saas.dunning_event.days_overdue IS 'pii:P0';
COMMENT ON COLUMN saas.dunning_event.outcome IS 'pii:P0 DONE | SKIPPED (e.g. tenant not ACTIVE) | FAILED';
COMMENT ON COLUMN saas.dunning_event.detail IS 'pii:P0 why skipped / failed';
CREATE INDEX dunning_event_time_ix ON saas.dunning_event (tenant_id, occurred_at);
CALL sys.enable_tenant_rls('saas.dunning_event');
CREATE POLICY platform_all ON saas.dunning_event FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.dunning_event TO yhrm_platform;
GRANT SELECT ON saas.dunning_event TO yhrm_app_saas;
