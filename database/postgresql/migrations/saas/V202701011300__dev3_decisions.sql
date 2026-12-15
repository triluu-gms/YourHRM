-- saas: PM/BA decisions on BR-SAAS-009 and BR-SAAS-036 (status report 2026-12-15, Dev3).
--
--   * D-dev3-02: an operator row of a feature flag replaces the configured toggle of the same key; deleting the row
--                goes back to the configuration -> the platform role may DELETE saas.feature_flag.
--   * D-dev3-04: when neither the requester nor the approver of a break-glass access is a SECURITY_OFFICER, a
--                SECURITY_OFFICER is told at once and must review the access afterwards within 24 h
--                (security_review_*; reviewer <> requester and <> approver), an overdue review raises an alert once.
--   * D-dev3-05: the tenant notice has its 24 h deadline monitored: an access whose notice was not recorded by
--                notify_due_at raises an operations alert once (notify_overdue_alerted_at).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

GRANT DELETE ON saas.feature_flag TO yhrm_platform;

ALTER TABLE saas.break_glass_request
  ADD COLUMN requester_security_officer boolean NOT NULL DEFAULT false,
  ADD COLUMN security_review_required   boolean NOT NULL DEFAULT false,
  ADD COLUMN security_review_due_at     timestamptz,
  ADD COLUMN reviewed_at                timestamptz,
  ADD COLUMN reviewed_by                uuid,
  ADD COLUMN reviewed_by_display        text,
  ADD COLUMN review_note                text,
  ADD COLUMN review_overdue_alerted_at  timestamptz,
  ADD CONSTRAINT break_glass_request_review_due_ck
    CHECK (security_review_required = (security_review_due_at IS NOT NULL)),
  ADD CONSTRAINT break_glass_request_review_ck
    CHECK ((reviewed_at IS NULL) = (reviewed_by IS NULL)
           AND (reviewed_by IS NULL OR (security_review_required AND reviewed_by <> requested_by
                                        AND reviewed_by IS DISTINCT FROM decided_by)));
CREATE INDEX break_glass_request_review_ix ON saas.break_glass_request (security_review_due_at)
  WHERE security_review_required AND reviewed_at IS NULL;
COMMENT ON COLUMN saas.break_glass_request.requester_security_officer IS 'pii:P0 the requester held SECURITY_OFFICER';
COMMENT ON COLUMN saas.break_glass_request.security_review_required IS
  'pii:P0 no SECURITY_OFFICER took part: post-review by one within 24 h (D-dev3-04)';
COMMENT ON COLUMN saas.break_glass_request.security_review_due_at IS 'pii:P0 approval + 24 h';
COMMENT ON COLUMN saas.break_glass_request.reviewed_at IS 'pii:P0';
COMMENT ON COLUMN saas.break_glass_request.reviewed_by IS 'pii:P1 operator id of the reviewing SECURITY_OFFICER';
COMMENT ON COLUMN saas.break_glass_request.reviewed_by_display IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_request.review_note IS 'pii:P1';
COMMENT ON COLUMN saas.break_glass_request.review_overdue_alerted_at IS 'pii:P0 overdue review alert raised';

ALTER TABLE saas.break_glass_access ADD COLUMN notify_overdue_alerted_at timestamptz;
COMMENT ON COLUMN saas.break_glass_access.notify_overdue_alerted_at IS
  'pii:P0 the 24 h tenant notice was not recorded in time: operations alert raised (D-dev3-05)';
