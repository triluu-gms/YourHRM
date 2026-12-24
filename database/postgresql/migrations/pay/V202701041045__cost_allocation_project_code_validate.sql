-- pay: validates the CHECK constraints added NOT VALID by V202701041044 (project codes, decision PAY-P2-07), in a
-- transaction of their own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.cost_allocation VALIDATE CONSTRAINT cost_allocation_target_ck;
ALTER TABLE pay.cost_allocation VALIDATE CONSTRAINT cost_allocation_project_ck;
ALTER TABLE pay.gl_journal_line VALIDATE CONSTRAINT gl_journal_line_project_ck;
