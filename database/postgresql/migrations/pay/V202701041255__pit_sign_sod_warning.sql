-- pay: segregation of duties between issuing and signing a PIT withholding certificate (BR-PAY-059 P2, decision
-- PAY-P2-23, Payroll phase 2, Dev3).
--
--   Issuing needs pay.pit.declaration, signing and sending only pay.pit_sign.execute (+ pay.pit.view). When the
--   signer is the user who issued the certificate the signing is WARNed by default and recorded here; a tenant SoD
--   rule (core.sod_rule SAME_ACTOR pay.pit.declaration -> pay.pit_sign.execute, enforcement BLOCK) refuses it.
--     * sod_warning  the SoD rule code(s) the signing broke at WARN level (NULL: none)
-- Expand only: one nullable column on a Dev3 table.
SET lock_timeout = '3s';
SET statement_timeout = '30s';

ALTER TABLE pay.pit_certificate_sign ADD COLUMN sod_warning text;
COMMENT ON COLUMN pay.pit_certificate_sign.sod_warning IS
  'pii:P0 SoD rule(s) broken at WARN level by the signer (issuer = signer, PAY-P2-23)';
