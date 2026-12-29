-- att (Dev1 ta-p2): shift swaps between colleagues (BR-ATT-019, đổi ca).
--
--   att.shift_swap_request  an employee (requester) asks a colleague (partner) of the same published roster to swap
--                           their planned days on requester_date and partner_date (the same date when they swap shifts
--                           of one day). On approval the roster lines of both employees on those dates exchange their
--                           day kind and shift (line_version + 1). Flow: PENDING_PARTNER (the colleague accepts or
--                           declines) -> PENDING_APPROVAL (Core workflow att.SHIFT_SWAP, the shift lead) -> APPROVED /
--                           REJECTED; CANCELLED by the requester while pending; FAILED when the lines changed meanwhile
--                           or the swap broke a blocking roster rule at approval. The line versions seen at the request
--                           guard against changes in between.
-- Expand only: one new table.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE att.shift_swap_request (
  tenant_id                uuid NOT NULL,
  id                       uuid NOT NULL DEFAULT sys.uuid_v7(),
  roster_id                uuid NOT NULL,
  legal_entity_id          uuid NOT NULL,                  -- -> core.legal_entity (soft)
  org_unit_id              uuid NOT NULL,                  -- -> core.org_unit (soft), the roster's
  requester_employment_id  uuid NOT NULL,                  -- -> hr.employment (soft)
  requester_date           date NOT NULL,
  partner_employment_id    uuid NOT NULL,                  -- -> hr.employment (soft)
  partner_date             date NOT NULL,
  line_versions            jsonb NOT NULL,                 -- {"<line id>": line_version} of the 2..4 lines swapped
  reason_text              text NOT NULL,
  status                   text NOT NULL DEFAULT 'PENDING_PARTNER',
  partner_answered_at      timestamptz,
  partner_note             text,
  workflow_instance_id     uuid,                           -- -> core.workflow_instance (soft)
  decided_at               timestamptz,
  decided_by               uuid,
  failure_reason           text,
  created_at               timestamptz NOT NULL DEFAULT now(),
  created_by               uuid,
  updated_at               timestamptz NOT NULL DEFAULT now(),
  updated_by               uuid,
  version                  int NOT NULL DEFAULT 0,
  CONSTRAINT shift_swap_request_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT shift_swap_request_roster_fk FOREIGN KEY (tenant_id, roster_id) REFERENCES att.roster (tenant_id, id),
  CONSTRAINT shift_swap_request_parties_ck CHECK (requester_employment_id <> partner_employment_id),
  CONSTRAINT shift_swap_request_span_ck CHECK (abs(requester_date - partner_date) <= 62),
  CONSTRAINT shift_swap_request_status_ck CHECK (status IN
    ('PENDING_PARTNER','PENDING_APPROVAL','APPROVED','DECLINED','REJECTED','CANCELLED','FAILED')),
  CONSTRAINT shift_swap_request_reason_ck CHECK (length(btrim(reason_text)) BETWEEN 1 AND 1000),
  CONSTRAINT shift_swap_request_failed_ck CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL))
);
CREATE INDEX shift_swap_request_requester_ix ON att.shift_swap_request (tenant_id, requester_employment_id, requester_date);
CREATE INDEX shift_swap_request_partner_ix ON att.shift_swap_request (tenant_id, partner_employment_id, partner_date);
CREATE INDEX shift_swap_request_roster_ix ON att.shift_swap_request (tenant_id, roster_id, status);

COMMENT ON TABLE att.shift_swap_request IS 'Shift swaps between colleagues of a published roster, BR-ATT-019';
COMMENT ON COLUMN att.shift_swap_request.tenant_id IS 'pii:P0 tenant';
COMMENT ON COLUMN att.shift_swap_request.id IS 'pii:P0 UUIDv7';
COMMENT ON COLUMN att.shift_swap_request.roster_id IS 'pii:P0 published roster of both lines';
COMMENT ON COLUMN att.shift_swap_request.legal_entity_id IS 'pii:P0 legal entity of the roster (soft reference)';
COMMENT ON COLUMN att.shift_swap_request.org_unit_id IS 'pii:P0 org unit of the roster (soft reference, data scope)';
COMMENT ON COLUMN att.shift_swap_request.requester_employment_id IS 'pii:P1 employment asking for the swap';
COMMENT ON COLUMN att.shift_swap_request.requester_date IS 'pii:P0 planned day the requester gives away';
COMMENT ON COLUMN att.shift_swap_request.partner_employment_id IS 'pii:P1 colleague asked to swap';
COMMENT ON COLUMN att.shift_swap_request.partner_date IS 'pii:P0 planned day of the colleague taken over';
COMMENT ON COLUMN att.shift_swap_request.line_versions IS 'pii:P0 roster line versions seen at the request';
COMMENT ON COLUMN att.shift_swap_request.reason_text IS 'pii:P1 why the requester asks for the swap';
COMMENT ON COLUMN att.shift_swap_request.status IS
  'pii:P0 PENDING_PARTNER | PENDING_APPROVAL | APPROVED | DECLINED | REJECTED | CANCELLED | FAILED';
COMMENT ON COLUMN att.shift_swap_request.partner_answered_at IS 'pii:P0 when the colleague accepted or declined';
COMMENT ON COLUMN att.shift_swap_request.partner_note IS 'pii:P1 note of the colleague';
COMMENT ON COLUMN att.shift_swap_request.workflow_instance_id IS 'pii:P0 approval of the shift lead (Core workflow)';
COMMENT ON COLUMN att.shift_swap_request.decided_at IS 'pii:P0 final decision';
COMMENT ON COLUMN att.shift_swap_request.decided_by IS 'pii:P1 user account of the final decision';
COMMENT ON COLUMN att.shift_swap_request.failure_reason IS 'pii:P0 why an approved swap could not be applied';
COMMENT ON COLUMN att.shift_swap_request.created_at IS 'pii:P0 created';
COMMENT ON COLUMN att.shift_swap_request.created_by IS 'pii:P1 user account that created the request';
COMMENT ON COLUMN att.shift_swap_request.updated_at IS 'pii:P0 last change';
COMMENT ON COLUMN att.shift_swap_request.updated_by IS 'pii:P1 user account of the last change';
COMMENT ON COLUMN att.shift_swap_request.version IS 'pii:P0 optimistic lock';

CALL sys.enable_tenant_rls('att.shift_swap_request'::regclass);
CALL sys.attach_touch_trigger('att.shift_swap_request'::regclass);
CALL audit.attach_row_audit('att.shift_swap_request'::regclass);
GRANT SELECT, INSERT, UPDATE ON att.shift_swap_request TO yhrm_app_att;
