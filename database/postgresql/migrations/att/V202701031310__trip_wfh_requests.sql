-- att: business trips and work-from-home as their own approved requests (BR-ATT-070, T&A phase 2, Dev4).
-- The P2 tables att.business_trip / att.remote_work_request exist since the baseline; this adds what the request flow
-- needs: the person (subject of the Core workflow, "my requests"), the duration in working days, the decision and the
-- cancellation (an APPROVED trip / WFH is cancelled with a reason: the employee before the start, HR at any time).
-- Approved days reach daily processing as the trip codes CT / CTNN or WFH (counted as worked); att.BusinessTripApproved
-- (ATT-P-08) tells People (per diem / expenses).
-- Expand only: nullable columns on two empty P2 tables.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE att.business_trip
  ADD COLUMN person_id      uuid,
  ADD COLUMN duration_days  numeric(9,4),
  ADD COLUMN decided_at     timestamptz,
  ADD COLUMN decided_by     uuid,
  ADD COLUMN cancelled_at   timestamptz,
  ADD COLUMN cancelled_by   uuid,
  ADD COLUMN cancel_reason  text;
COMMENT ON COLUMN att.business_trip.person_id IS 'pii:P1 person of the employment (soft reference, workflow subject)';
COMMENT ON COLUMN att.business_trip.duration_days IS 'pii:P1 working days of the trip by the schedule (half days 0.5)';
COMMENT ON COLUMN att.business_trip.decided_at IS 'pii:P0 when the approval ended (APPROVED / REJECTED)';
COMMENT ON COLUMN att.business_trip.decided_by IS 'pii:P1 user account of the last approver';
COMMENT ON COLUMN att.business_trip.cancelled_at IS 'pii:P0 when the request was withdrawn or cancelled';
COMMENT ON COLUMN att.business_trip.cancelled_by IS 'pii:P1 user account that withdrew or cancelled it';
COMMENT ON COLUMN att.business_trip.cancel_reason IS 'pii:P1 why it was cancelled (required for an approved trip)';

ALTER TABLE att.remote_work_request
  ADD COLUMN person_id      uuid,
  ADD COLUMN duration_days  numeric(9,4),
  ADD COLUMN decided_at     timestamptz,
  ADD COLUMN decided_by     uuid,
  ADD COLUMN cancelled_at   timestamptz,
  ADD COLUMN cancelled_by   uuid,
  ADD COLUMN cancel_reason  text;
COMMENT ON COLUMN att.remote_work_request.person_id IS 'pii:P1 person of the employment (soft reference, workflow subject)';
COMMENT ON COLUMN att.remote_work_request.duration_days IS 'pii:P1 working days of the request by the schedule (half days 0.5)';
COMMENT ON COLUMN att.remote_work_request.decided_at IS 'pii:P0 when the approval ended (APPROVED / REJECTED)';
COMMENT ON COLUMN att.remote_work_request.decided_by IS 'pii:P1 user account of the last approver';
COMMENT ON COLUMN att.remote_work_request.cancelled_at IS 'pii:P0 when the request was withdrawn or cancelled';
COMMENT ON COLUMN att.remote_work_request.cancelled_by IS 'pii:P1 user account that withdrew or cancelled it';
COMMENT ON COLUMN att.remote_work_request.cancel_reason IS 'pii:P1 why it was cancelled (required for an approved request)';

ALTER TABLE att.business_trip ADD CONSTRAINT business_trip_overseas_ck
  CHECK (NOT is_overseas OR country_code IS NOT NULL) NOT VALID;
ALTER TABLE att.business_trip VALIDATE CONSTRAINT business_trip_overseas_ck;
ALTER TABLE att.business_trip ADD CONSTRAINT business_trip_cancel_reason_ck
  CHECK (cancel_reason IS NULL OR length(cancel_reason) <= 1000) NOT VALID;
ALTER TABLE att.business_trip VALIDATE CONSTRAINT business_trip_cancel_reason_ck;
ALTER TABLE att.remote_work_request ADD CONSTRAINT remote_work_request_cancel_reason_ck
  CHECK (cancel_reason IS NULL OR length(cancel_reason) <= 1000) NOT VALID;
ALTER TABLE att.remote_work_request VALIDATE CONSTRAINT remote_work_request_cancel_reason_ck;
