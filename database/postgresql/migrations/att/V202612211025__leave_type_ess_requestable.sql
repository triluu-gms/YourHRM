-- ATT-061 (BR-ATT-061/062, status report 2026-12-07 §3.3, Q5 default proposal): which leave types an employee may
-- request on ESS. Leave types without a balance (sick, child sick, maternity ... paid by the SI fund) must be
-- requestable on ESS; the service refuses switching them off. A balance-tracked type (annual leave, TOIL ...) is
-- requestable unless the tenant switches it off. HR / managers holding att.leave_request.manage may still file any
-- active type on an employee's behalf.
SET lock_timeout = '3s';

ALTER TABLE att.leave_type ADD COLUMN ess_requestable boolean NOT NULL DEFAULT true;

COMMENT ON COLUMN att.leave_type.ess_requestable IS
  'pii:P0 the employee may request this type on ESS (BR-ATT-061); always true for types without a balance (Q5)';
