-- pay: deduction orders may come from a material liability decided in People (BR-PPL-083 -> BR-PAY-092, decision
-- PAY-P2C-09, P2C round 2 Dev6): Payroll consumes people.MaterialLiabilityDecided and opens a DAMAGE_COMPENSATION
-- order with that source. The CHECK is widened (the new one accepts every old value), added NOT VALID and validated in
-- V202702031511 in a transaction of its own.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

-- squawk-ignore ban-drop-constraint
ALTER TABLE pay.deduction_order DROP CONSTRAINT IF EXISTS deduction_order_source_ck;
ALTER TABLE pay.deduction_order ADD CONSTRAINT deduction_order_source_ck CHECK (source_type IS NULL OR source_type IN
  ('people.DisciplinaryDecision','people.AdvanceDeductionRequested','people.TrainingRefundRequested',
   'people.MaterialLiabilityDecided','COURT','MANUAL'))
  NOT VALID;
COMMENT ON COLUMN pay.deduction_order.source_type IS
  'pii:P1 people.DisciplinaryDecision | people.AdvanceDeductionRequested | people.TrainingRefundRequested | people.MaterialLiabilityDecided | COURT | MANUAL';
