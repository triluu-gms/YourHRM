-- hr (P2C Dev8, gap 4): a discipline case reaches CLOSED (BR-PPL-080/084), the status existed but was never set:
--   * a DISMISSAL approved by the workflow is CLOSED at once (it is never expunged, art. 126 [verify-legal]);
--   * HR closes a case after the hearing without a sanction (no violation established), with the reason.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE hr.discipline_case
  ADD COLUMN closed_on    date,
  ADD COLUMN close_reason text;
ALTER TABLE hr.discipline_case ADD CONSTRAINT discipline_case_closed_ck
  CHECK (status <> 'CLOSED' OR closed_on IS NOT NULL) NOT VALID;
ALTER TABLE hr.discipline_case VALIDATE CONSTRAINT discipline_case_closed_ck;
COMMENT ON COLUMN hr.discipline_case.closed_on IS 'pii:P1 date the case was closed (dismissal decided or closed without sanction)';
COMMENT ON COLUMN hr.discipline_case.close_reason IS 'pii:P2 why HR closed the case without a sanction (free text)';
