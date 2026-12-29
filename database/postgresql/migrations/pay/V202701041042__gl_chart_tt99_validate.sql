-- pay: validates the CHECK constraints widened NOT VALID by V202701041041 (TT99, decision PAY-P2-05), in a
-- transaction of their own so that the validation takes only a SHARE UPDATE EXCLUSIVE lock (reads and writes go on).
SET lock_timeout = '3s';
SET statement_timeout = '600s';

ALTER TABLE pay.gl_mapping VALIDATE CONSTRAINT gl_mapping_coa_ck;
ALTER TABLE pay.starter_template_application VALIDATE CONSTRAINT starter_template_application_coa_ck;
