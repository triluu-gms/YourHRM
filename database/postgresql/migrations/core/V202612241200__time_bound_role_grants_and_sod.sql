-- core (Dev3 core-p2): time-bound role grants with approval (BR-CORE-036) and segregation of duties (BR-CORE-037).
--
-- 1. core.role_grant_request: a grant of a PRIVILEGED role (a role holding a permission with is_privileged) waits for
--    approval through the workflow engine (process type core.ROLE_GRANT). The request keeps the full grant (role,
--    scope, period, reason) and becomes a core.role_assignment row when the workflow is approved.
-- 2. core.role_assignment: link to the request it came from, and the bookkeeping of the expiry job (reminder sent,
--    expiry processed: authorisation cache evicted, holder notified, core.RoleAssignmentChanged(EXPIRED) published).
-- core.sod_rule already exists in the baseline (002_core.sql 9j); no change.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.role_grant_request (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  user_id              uuid NOT NULL,
  role_id              uuid NOT NULL,
  scope_type           text NOT NULL,
  scope_ids            uuid[] NOT NULL DEFAULT '{}',
  include_subtree      boolean NOT NULL DEFAULT true,
  valid_from           date NOT NULL,
  valid_to             date,
  reason               text NOT NULL,
  status               text NOT NULL DEFAULT 'PENDING',
  workflow_instance_id uuid,                         -- -> core.workflow_instance (soft, same schema)
  assignment_id        uuid,                         -- the role_assignment created on approval
  sod_warnings         jsonb NOT NULL DEFAULT '[]'::jsonb,
  requested_by         uuid,
  decided_at           timestamptz,
  decision_note        text,
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT role_grant_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT role_grant_request_user_fk FOREIGN KEY (tenant_id, user_id) REFERENCES core.user_account (tenant_id, id),
  CONSTRAINT role_grant_request_role_fk FOREIGN KEY (tenant_id, role_id) REFERENCES core.role (tenant_id, id),
  CONSTRAINT role_grant_request_scope_ck CHECK (scope_type IN ('TENANT','LEGAL_ENTITY','LOCATION','ORG_UNIT',
                                                               'SELF','DIRECT_REPORTS','ALL_REPORTS')),
  CONSTRAINT role_grant_request_scope_ids_ck CHECK (
    (scope_type IN ('LEGAL_ENTITY','LOCATION','ORG_UNIT')) = (cardinality(scope_ids) > 0)),
  CONSTRAINT role_grant_request_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT role_grant_request_status_ck CHECK (status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN','CANCELLED',
                                                             'FAILED')),
  CONSTRAINT role_grant_request_reason_ck CHECK (length(btrim(reason)) > 0),
  CONSTRAINT role_grant_request_approved_ck CHECK ((status = 'APPROVED') = (assignment_id IS NOT NULL))
);
CREATE INDEX role_grant_request_user_ix ON core.role_grant_request (tenant_id, user_id);
CREATE INDEX role_grant_request_open_ix ON core.role_grant_request (tenant_id, status) WHERE status = 'PENDING';

COMMENT ON TABLE core.role_grant_request IS
  'BR-CORE-036: grant of a privileged role waiting for approval (workflow core.ROLE_GRANT)';
COMMENT ON COLUMN core.role_grant_request.tenant_id IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.id IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.user_id IS 'pii:P1 grantee';
COMMENT ON COLUMN core.role_grant_request.role_id IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.scope_type IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.scope_ids IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.include_subtree IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.valid_from IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.valid_to IS 'pii:P0 exclusive end, like role_assignment.valid_to';
COMMENT ON COLUMN core.role_grant_request.reason IS 'pii:P1 business justification shown to the approvers';
COMMENT ON COLUMN core.role_grant_request.status IS 'pii:P0 PENDING | APPROVED | REJECTED | WITHDRAWN | CANCELLED | FAILED';
COMMENT ON COLUMN core.role_grant_request.workflow_instance_id IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.assignment_id IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.sod_warnings IS 'pii:P0 SoD rules (WARN) the grant conflicts with at request time';
COMMENT ON COLUMN core.role_grant_request.requested_by IS 'pii:P1';
COMMENT ON COLUMN core.role_grant_request.decided_at IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.decision_note IS 'pii:P1 why the approved grant could not be applied (FAILED)';
COMMENT ON COLUMN core.role_grant_request.created_at IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.updated_at IS 'pii:P0';
COMMENT ON COLUMN core.role_grant_request.version IS 'pii:P0';

CALL sys.enable_tenant_rls('core.role_grant_request');
CALL sys.attach_touch_trigger('core.role_grant_request');
CALL audit.attach_row_audit('core.role_grant_request');
GRANT SELECT, INSERT, UPDATE ON core.role_grant_request TO yhrm_app_core;

ALTER TABLE core.role_assignment
  ADD COLUMN grant_request_id    uuid,
  ADD COLUMN expiry_reminded_at  timestamptz,
  ADD COLUMN expiry_processed_at timestamptz;
COMMENT ON COLUMN core.role_assignment.grant_request_id IS 'pii:P0 core.role_grant_request approved into this assignment';
COMMENT ON COLUMN core.role_assignment.expiry_reminded_at IS 'pii:P0 the holder was reminded of the coming end (BR-CORE-036)';
COMMENT ON COLUMN core.role_assignment.expiry_processed_at IS
  'pii:P0 the expiry job handled the end of the assignment (cache evicted, holder notified)';
-- No new index on role_assignment: the expiry job scans one tenant's assignments (small) through role_assignment_pk.
