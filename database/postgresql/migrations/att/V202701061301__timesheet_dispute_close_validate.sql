-- att: validates the CHECK added NOT VALID by V202701061300 (T&A P2 round 3 Dev4), in a transaction of its own so
-- that the validation takes only a SHARE UPDATE EXCLUSIVE lock.
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE att.timesheet_confirmation VALIDATE CONSTRAINT timesheet_confirmation_dispute_close_ck;
