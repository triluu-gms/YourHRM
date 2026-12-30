-- att (P2C Dev3, BR-ATT-002): a holiday draft may hold the full VN pack of the year (11 days: Tết Dương lịch, Tết Âm
-- lịch, Giỗ Tổ, 30/4, 1/5, 2/9 and its adjacent day), not only the lunar days. Still a draft for review, every line
-- [verify-legal] (decision ATT-002: nothing reaches the platform template nor daily processing before an apply).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE att.holiday_draft DROP CONSTRAINT IF EXISTS holiday_draft_generator_ck;
ALTER TABLE att.holiday_draft ADD CONSTRAINT holiday_draft_generator_ck
  CHECK (generator IN ('LUNAR_VN','VN_PACK')) NOT VALID;
ALTER TABLE att.holiday_draft VALIDATE CONSTRAINT holiday_draft_generator_ck;
COMMENT ON COLUMN att.holiday_draft.generator IS
  'pii:P0 LUNAR_VN (lunar days only) | VN_PACK (the 11 days of the year); astronomical algorithm, UTC+7';
