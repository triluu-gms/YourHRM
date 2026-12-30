-- saas: default retention of candidate data (REC-P2C-02, BR-REC-061; NĐ 13/2023 storage limitation) [verify-legal Q-06]
--   * platform (sentinel-tenant) policies: CANDIDATE 12 months after the application closed (LAST_ACTIVITY) and
--     CANDIDATE_TALENT_POOL 24 months after the consent (RECORD_DATE), action ANONYMISE. Recruitment's
--     RecCandidateRetention already handles both categories; nothing is applied until the category's apply switch is
--     turned on (D-dev2-12, SAAS-P2C-05).
--   * retention_policy.max_retention_period: a ceiling. A tenant override of a category with a ceiling may only shorten
--     the period (trigger); the platform row itself never exceeds its ceiling (CHECK). Hired candidates are not in
--     these categories (their data moved to People for employment).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.retention_policy ADD COLUMN max_retention_period interval;
ALTER TABLE saas.retention_policy ADD CONSTRAINT retention_policy_max_ck
  CHECK (max_retention_period IS NULL OR retention_period <= max_retention_period);
COMMENT ON COLUMN saas.retention_policy.max_retention_period IS
  'pii:P0 ceiling of the retention period (platform row): a tenant override may only shorten it (REC-P2C-02)';

-- A tenant override may not keep data longer than the platform ceiling of its category.
CREATE OR REPLACE FUNCTION saas.tg_retention_policy_ceiling()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
  v_max interval;
BEGIN
  IF NEW.tenant_id = sys.global_tenant_id() THEN
    RETURN NEW;
  END IF;
  SELECT p.max_retention_period INTO v_max
    FROM saas.retention_policy p
   WHERE p.tenant_id = sys.global_tenant_id() AND p.data_category = NEW.data_category;
  IF v_max IS NOT NULL AND NEW.retention_period > v_max THEN
    RAISE EXCEPTION 'retention of % cannot exceed % for a tenant (only shorter)', NEW.data_category, v_max
      USING ERRCODE = '23514', CONSTRAINT = 'retention_policy_tenant_ceiling';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER retention_policy_ceiling
  BEFORE INSERT OR UPDATE OF retention_period, data_category, tenant_id ON saas.retention_policy
  FOR EACH ROW EXECUTE FUNCTION saas.tg_retention_policy_ceiling();

INSERT INTO saas.retention_policy (tenant_id, data_category, retention_period, legal_floor, anchor_event, action,
                                   max_retention_period)
VALUES (sys.global_tenant_id(), 'CANDIDATE', interval '12 months', NULL, 'LAST_ACTIVITY', 'ANONYMISE',
        interval '12 months'),
       (sys.global_tenant_id(), 'CANDIDATE_TALENT_POOL', interval '24 months', NULL, 'RECORD_DATE', 'ANONYMISE',
        interval '24 months')
ON CONFLICT (tenant_id, data_category) DO UPDATE
   SET max_retention_period = EXCLUDED.max_retention_period,
       retention_period = least(saas.retention_policy.retention_period, EXCLUDED.max_retention_period);
