-- saas: pricing decisions of PM/BA 2026-12-15 (BR-SAAS-010/013/014, D-dev1-02/05/06/07).
--   * D-dev1-02 [verify-legal]: a price book declares its VAT group explicitly; no default "RATE 0"
--     (0 % is not "not subject to VAT"). A draft invoice may be made without one, issuing it is refused.
--   * D-dev1-05: a promotion code can be marked non-stackable (not combined with other discounts).
--   * D-dev1-07: ACTIVE_USER is renamed ACTIVE_ACCOUNTS (accounts in status ACTIVE, reference only, never billed);
--     ACTIVE_USERS (signed in during the period) is reserved for when sign-in events exist. Frozen rows keep the old
--     code (immutable); readers treat both the same.
SET lock_timeout = '3s';
SET statement_timeout = '120s';

ALTER TABLE saas.price_book ALTER COLUMN vat_category DROP DEFAULT;
ALTER TABLE saas.price_book ALTER COLUMN vat_category DROP NOT NULL;
COMMENT ON COLUMN saas.price_book.vat_category IS
  'pii:P0 RATE (vat_rate applies) | EXEMPT (khong chiu thue) | NOT_DECLARED; NULL = not declared yet, issuing refused [verify-legal]';

ALTER TABLE saas.promo_code ADD COLUMN stackable boolean NOT NULL DEFAULT true;
COMMENT ON COLUMN saas.promo_code.stackable IS
  'pii:P0 false = not combined with other promotions or the prepay discount: the larger discount applies';

ALTER TABLE saas.usage_record DROP CONSTRAINT usage_record_metric_ck;
ALTER TABLE saas.usage_record ADD CONSTRAINT usage_record_metric_ck
  CHECK (metric_code IN ('BILLABLE_PERSON', 'ACTIVE_ACCOUNTS', 'ACTIVE_USERS', 'ACTIVE_USER', 'STORAGE_GB', 'API_CALL',
                         'EMAIL_SENT', 'SMS_SENT', 'ZNS_SENT', 'ESIGN_TXN'));
UPDATE saas.usage_record SET metric_code = 'ACTIVE_ACCOUNTS' WHERE metric_code = 'ACTIVE_USER' AND NOT is_frozen;
COMMENT ON COLUMN saas.usage_record.metric_code IS
  'pii:P0 BILLABLE_PERSON | ACTIVE_ACCOUNTS | ACTIVE_USERS | STORAGE_GB | API_CALL | EMAIL_SENT | SMS_SENT | ZNS_SENT | ESIGN_TXN (ACTIVE_USER = legacy ACTIVE_ACCOUNTS)';
