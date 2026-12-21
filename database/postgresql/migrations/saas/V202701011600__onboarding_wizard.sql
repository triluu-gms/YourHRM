-- saas: onboarding wizard of a new tenant (BR-SAAS-074): company & legal entity -> org structure -> policies (work
-- schedule, leave, pay calendar) -> employee import -> user invitations -> go-live checklist, with % progress.
-- Most steps are DONE from the owning modules' data (saas.api.OnboardingSignals, read in the tenant's context); this
-- table only keeps what the admin states: a step marked done by hand (no signal yet, e.g. a module not bought) or
-- skipped, with who and when.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.onboarding_step_state (
  tenant_id   uuid        NOT NULL,
  step_code   text        NOT NULL,
  state       text        NOT NULL,
  note        text,
  set_by      uuid        NOT NULL,
  set_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT onboarding_step_state_pk PRIMARY KEY (tenant_id, step_code),
  CONSTRAINT onboarding_step_state_code_ck CHECK (step_code IN ('COMPANY','ORG_STRUCTURE','WORK_SCHEDULE','LEAVE_POLICY',
    'PAY_CALENDAR','EMPLOYEE_IMPORT','USER_INVITES','GO_LIVE')),
  CONSTRAINT onboarding_step_state_state_ck CHECK (state IN ('MANUAL_DONE','SKIPPED')),
  CONSTRAINT onboarding_step_state_note_ck CHECK (note IS NULL OR length(note) <= 500)
);
COMMENT ON TABLE saas.onboarding_step_state IS
  '[T] Onboarding wizard steps the tenant admin marked done by hand or skipped (BR-SAAS-074).';
COMMENT ON COLUMN saas.onboarding_step_state.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.onboarding_step_state.step_code IS 'pii:P0';
COMMENT ON COLUMN saas.onboarding_step_state.state IS 'pii:P0 MANUAL_DONE | SKIPPED';
COMMENT ON COLUMN saas.onboarding_step_state.note IS 'pii:P0 why (free text, no personal data expected)';
COMMENT ON COLUMN saas.onboarding_step_state.set_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.onboarding_step_state.set_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.onboarding_step_state'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.onboarding_step_state TO yhrm_app_saas;
