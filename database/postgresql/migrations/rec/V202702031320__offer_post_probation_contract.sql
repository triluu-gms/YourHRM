-- rec (P2C round 2, R2-Dev4, decision PPL-P2C-20): an offer with probation may name the labour contract promised
-- after it (DEFINITE with its term in months 1..36, or INDEFINITE). Optional; it travels in the assignment group of
-- rec.CandidateHired (payload v1, backward compatible) and People uses it as the first prefill source of the
-- probation-result draft (else the tenant default hr.contract.after_probation.*).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.offer ADD COLUMN post_probation_contract_type_code text;
ALTER TABLE rec.offer ADD COLUMN post_probation_term_months smallint;
ALTER TABLE rec.offer ADD CONSTRAINT offer_post_probation_ck CHECK (
  (post_probation_contract_type_code IS NULL AND post_probation_term_months IS NULL)
  OR (post_probation_contract_type_code = 'INDEFINITE' AND post_probation_term_months IS NULL)
  OR (post_probation_contract_type_code = 'DEFINITE' AND post_probation_term_months BETWEEN 1 AND 36)) NOT VALID;
ALTER TABLE rec.offer VALIDATE CONSTRAINT offer_post_probation_ck;
COMMENT ON COLUMN rec.offer.post_probation_contract_type_code IS 'pii:P1 DEFINITE / INDEFINITE contract promised after the probation (PPL-P2C-20)';
COMMENT ON COLUMN rec.offer.post_probation_term_months IS 'pii:P1 term of the DEFINITE contract after the probation, 1..36 (PPL-P2C-20)';
