-- core: the master-data release job (MasterDataReleaseLoader, run as yhrm_platform) writes global code values
-- (sentinel tenant), e.g. the 54 ethnic groups (BR-CORE-082, review 2026-12-07 X5). 002_core granted the platform
-- role the other global tables but not core.code_value, whose RLS (enable_tenant_or_global_rls) only targets
-- yhrm_app. Same pattern as 004_att v0.9 platform_global: sentinel-tenant rows only, never a tenant's override.
SET lock_timeout = '3s';

GRANT SELECT, INSERT, UPDATE ON core.code_value TO yhrm_platform;
DROP POLICY IF EXISTS platform_global ON core.code_value;
CREATE POLICY platform_global ON core.code_value AS PERMISSIVE FOR ALL TO yhrm_platform
  USING (tenant_id = sys.global_tenant_id()) WITH CHECK (tenant_id = sys.global_tenant_id());
