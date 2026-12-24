-- att: HR closes a timesheet dispute that carries only a comment (T&A phase 2 round 3, Dev4; decision
-- D-ta-r2-dev4-02 of 2026-12-24, decision-log TA-P2-07..09).
--
--   * att.timesheet_confirmation.dispute_closed_at / _by / dispute_close_reason
--         a DISPUTED answer without correction requests (a comment only) has no workflow that decides it; HR closes
--         it with a reason (audited, permission att.timesheet_dispute.close). Until then it is an open dispute and
--         the manager sign-off of the unit is refused (409 open-disputes). A new answer of the employee clears the
--         three columns.
-- Expand only: nullable columns and a CHECK added NOT VALID (validated in V202701061301). The table keeps its tenant
-- RLS (ENABLE + FORCE, V202701031330) and its row audit; no new table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE att.timesheet_confirmation
  ADD COLUMN dispute_closed_at timestamptz,
  ADD COLUMN dispute_closed_by uuid,
  ADD COLUMN dispute_close_reason text;
ALTER TABLE att.timesheet_confirmation ADD CONSTRAINT timesheet_confirmation_dispute_close_ck
  CHECK ((dispute_closed_at IS NULL AND dispute_close_reason IS NULL)
      OR (dispute_closed_at IS NOT NULL AND dispute_close_reason IS NOT NULL
          AND length(dispute_close_reason) BETWEEN 1 AND 1000)) NOT VALID;
COMMENT ON COLUMN att.timesheet_confirmation.dispute_closed_at IS
  'pii:P0 when HR closed the dispute (comment-only disputes, D-ta-r2-dev4-02); null = not closed';
COMMENT ON COLUMN att.timesheet_confirmation.dispute_closed_by IS 'pii:P1 user account of HR who closed the dispute';
COMMENT ON COLUMN att.timesheet_confirmation.dispute_close_reason IS 'pii:P1 why HR closed the dispute';
