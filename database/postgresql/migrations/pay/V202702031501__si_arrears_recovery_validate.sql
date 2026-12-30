-- pay: validates the CHECK added NOT VALID by V202702031500 (kind of an SI arrear recovery, PAY-P2C-01), in a
-- transaction of its own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock.
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.si_debt_recovery VALIDATE CONSTRAINT si_debt_recovery_kind_ck;
