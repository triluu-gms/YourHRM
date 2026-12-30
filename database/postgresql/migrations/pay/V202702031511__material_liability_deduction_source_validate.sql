-- pay: validates the CHECK widened NOT VALID by V202702031510 (deduction order sources, PAY-P2C-09), in a transaction
-- of its own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.deduction_order VALIDATE CONSTRAINT deduction_order_source_ck;
