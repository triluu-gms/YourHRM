-- core: headcount change proposals from approved staffing plans (C-25, BR-CORE-022/024, decision CORE-P2-08 /
-- D-core-06, Dev A).
--
-- rec.StaffingPlanApproved no longer waits for a Core position-write API: Core turns each approved plan version into
-- a proposal. Every plan line carries an ABSOLUTE planned FTE (no increments), so applying overwrites the position's
-- fte_budget as an effective-dated change from the plan period start; replaying the same event is a no-op (one
-- proposal per plan version). Nothing is applied automatically: an admin reviews, applies or dismisses it.
--   * core.headcount_proposal       one per approved plan version (status PENDING / APPLIED / DISMISSED / SUPERSEDED)
--   * core.headcount_proposal_line  one per plan line (FTE now vs planned; lines without a Core position are shown
--                                   but cannot be applied: NO_POSITION)
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.headcount_proposal (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  source             text NOT NULL DEFAULT 'REC_STAFFING_PLAN',
  source_event_id    uuid,
  plan_id            uuid NOT NULL,                -- -> rec.staffing_plan (soft)
  plan_code          text NOT NULL,
  plan_version       int NOT NULL,
  superseded_plan_id uuid,
  legal_entity_id    uuid NOT NULL,
  effective_date     date NOT NULL,                -- plan period start
  period_end         date,
  status             text NOT NULL DEFAULT 'PENDING',
  decided_at         timestamptz,
  decided_by         uuid,
  decision_note      text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  updated_by         uuid,
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT headcount_proposal_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT headcount_proposal_plan_uq UNIQUE (tenant_id, source, plan_id),
  CONSTRAINT headcount_proposal_le_fk FOREIGN KEY (tenant_id, legal_entity_id)
    REFERENCES core.legal_entity (tenant_id, id),
  CONSTRAINT headcount_proposal_status_ck CHECK (status IN ('PENDING','APPLIED','DISMISSED','SUPERSEDED')),
  CONSTRAINT headcount_proposal_source_ck CHECK (source IN ('REC_STAFFING_PLAN')),
  CONSTRAINT headcount_proposal_decided_ck CHECK (status IN ('PENDING','SUPERSEDED') OR decided_at IS NOT NULL)
);
CREATE INDEX headcount_proposal_status_ix ON core.headcount_proposal (tenant_id, status, created_at);
COMMENT ON TABLE core.headcount_proposal IS
  'Headcount change proposal from an approved staffing plan (rec.StaffingPlanApproved, C-25; CORE-P2-08)';
COMMENT ON COLUMN core.headcount_proposal.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.source IS 'pii:P0 REC_STAFFING_PLAN';
COMMENT ON COLUMN core.headcount_proposal.source_event_id IS 'pii:P0 bus event that created the proposal';
COMMENT ON COLUMN core.headcount_proposal.plan_id IS 'pii:P0 soft reference to the approved plan version';
COMMENT ON COLUMN core.headcount_proposal.plan_code IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.plan_version IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.superseded_plan_id IS 'pii:P0 previous approved version of the plan';
COMMENT ON COLUMN core.headcount_proposal.legal_entity_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.effective_date IS 'pii:P0 plan period start: the FTE budgets change from it';
COMMENT ON COLUMN core.headcount_proposal.period_end IS 'pii:P0 plan period end (information)';
COMMENT ON COLUMN core.headcount_proposal.status IS 'pii:P0 PENDING / APPLIED / DISMISSED / SUPERSEDED';
COMMENT ON COLUMN core.headcount_proposal.decided_at IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.decided_by IS 'pii:P1 user account id';
COMMENT ON COLUMN core.headcount_proposal.decision_note IS 'pii:P1 reason of a dismissal / note of an application';
COMMENT ON COLUMN core.headcount_proposal.created_at IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal.updated_by IS 'pii:P1 user account id';
COMMENT ON COLUMN core.headcount_proposal.version IS 'pii:P0 optimistic lock token';
CALL sys.enable_tenant_rls('core.headcount_proposal'::regclass);
CALL sys.attach_touch_trigger('core.headcount_proposal'::regclass);
GRANT SELECT, INSERT, UPDATE ON core.headcount_proposal TO yhrm_app_core;
CALL audit.attach_row_audit('core.headcount_proposal'::regclass);

CREATE TABLE core.headcount_proposal_line (
  tenant_id              uuid NOT NULL,
  id                     uuid NOT NULL DEFAULT sys.uuid_v7(),
  proposal_id            uuid NOT NULL,
  plan_line_id           uuid NOT NULL,            -- -> rec.staffing_plan_line (soft)
  org_unit_id            uuid,
  position_id            uuid,
  proposed_position_ref  text,
  job_title_id           uuid,
  grade_id               uuid,
  planned_hc             int NOT NULL DEFAULT 0,
  planned_fte            numeric(7,2) NOT NULL,
  current_fte            numeric(7,2),             -- position budget on the effective date when proposed
  status                 text NOT NULL DEFAULT 'PENDING',
  applied_at             timestamptz,
  error_message          text,
  CONSTRAINT headcount_proposal_line_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT headcount_proposal_line_uq UNIQUE (tenant_id, proposal_id, plan_line_id),
  CONSTRAINT headcount_proposal_line_proposal_fk FOREIGN KEY (tenant_id, proposal_id)
    REFERENCES core.headcount_proposal (tenant_id, id),
  CONSTRAINT headcount_proposal_line_position_fk FOREIGN KEY (tenant_id, position_id)
    REFERENCES core.position (tenant_id, id),
  CONSTRAINT headcount_proposal_line_status_ck CHECK (status IN ('PENDING','APPLIED','UNCHANGED','DISMISSED',
                                                                  'NO_POSITION','FAILED')),
  CONSTRAINT headcount_proposal_line_fte_ck CHECK (planned_fte >= 0)
);
CREATE INDEX headcount_proposal_line_position_ix ON core.headcount_proposal_line (tenant_id, position_id)
  WHERE position_id IS NOT NULL;
COMMENT ON TABLE core.headcount_proposal_line IS
  'One plan line of a headcount proposal: absolute planned FTE of a position (CORE-P2-08)';
COMMENT ON COLUMN core.headcount_proposal_line.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.proposal_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.plan_line_id IS 'pii:P0 soft reference to the plan line';
COMMENT ON COLUMN core.headcount_proposal_line.org_unit_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.position_id IS 'pii:P0 null for a proposed (not yet created) position';
COMMENT ON COLUMN core.headcount_proposal_line.proposed_position_ref IS 'pii:P0 Recruitment''s key of a proposed position';
COMMENT ON COLUMN core.headcount_proposal_line.job_title_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.grade_id IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.planned_hc IS 'pii:P0 planned headcount (information)';
COMMENT ON COLUMN core.headcount_proposal_line.planned_fte IS 'pii:P0 absolute planned FTE: the new fte_budget';
COMMENT ON COLUMN core.headcount_proposal_line.current_fte IS 'pii:P0 position fte_budget on the effective date when proposed';
COMMENT ON COLUMN core.headcount_proposal_line.status IS
  'pii:P0 PENDING / APPLIED / UNCHANGED (budget already equal) / DISMISSED / NO_POSITION / FAILED';
COMMENT ON COLUMN core.headcount_proposal_line.applied_at IS 'pii:P0';
COMMENT ON COLUMN core.headcount_proposal_line.error_message IS 'pii:P0 why applying the line failed';
CALL sys.enable_tenant_rls('core.headcount_proposal_line'::regclass);
GRANT SELECT, INSERT, UPDATE ON core.headcount_proposal_line TO yhrm_app_core;
