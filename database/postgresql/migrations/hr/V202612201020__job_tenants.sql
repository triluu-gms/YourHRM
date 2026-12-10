-- hr: tenants People's daily jobs run for (AC audit 2026-12-10, US-PPL-019/038/051/054/066/069).
-- Until the SaaS job scheduler takes over, People's scheduler (PeopleJobScheduling) iterates these tenants and runs
-- each one in its own tenant context, so RLS confines all the work; like att.job_tenants() and pay.job_tenants().
-- Returns ids only, never rows.
SET lock_timeout = '3s';

CREATE OR REPLACE FUNCTION hr.job_tenants()
RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = hr, pg_temp
AS $$
  SELECT DISTINCT tenant_id FROM hr.employment
$$;
REVOKE EXECUTE ON FUNCTION hr.job_tenants() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION hr.job_tenants() TO yhrm_app_hr;
COMMENT ON FUNCTION hr.job_tenants() IS
  'tenant ids with People employments, for the daily People jobs (ids only, no rows); see PeopleJobScheduling';
