-- pay: validates the CHECK added NOT VALID by V202701041250 (PAY-P2-18), in a transaction of its own so that the
-- validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.pit_declaration VALIDATE CONSTRAINT pit_declaration_trigger_ck;
