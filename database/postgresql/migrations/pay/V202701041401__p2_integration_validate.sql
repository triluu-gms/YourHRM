-- pay: validates the CHECK constraint widened NOT VALID by V202701041400 (P2 close rules), in a transaction of its own
-- so that the validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.close_block_rule VALIDATE CONSTRAINT close_block_rule_code_ck;
