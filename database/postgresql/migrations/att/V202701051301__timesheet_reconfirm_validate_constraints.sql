-- att: validates the CHECK constraints added NOT VALID by V202701051300 (T&A P2 round 2 Dev4), in a transaction of
-- their own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock.
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE att.timesheet_confirmation VALIDATE CONSTRAINT timesheet_confirmation_status_ck;
ALTER TABLE att.timesheet_confirmation VALIDATE CONSTRAINT timesheet_confirmation_summary_ck;
