-- saas: tenant purge safeguards and the PM/BA decisions of 2026-12-15 (D-dev2-06, 07, 11).
--   D-dev2-06: TERMINATING = retention, TERMINATED = retention over, awaiting the purge. The purge job requires
--     TERMINATED + past purge_due_at + no TENANT legal hold; sys.purge_bypass itself checks no state (DDL unchanged),
--     only its comment said TERMINATING.
--   D-dev2-07: the operator access log and the support grants it references are vendor records (BRD P8 "audit of the
--     operator's actions"): kept after the purge, exported to the tenant. Their retention is the legal parameter
--     RETENTION.OPERATOR_ACCESS_LOG_YEARS [verify-legal]; without it nothing is deleted.
--   D-dev2-11: the purge window ticket (change request of the GRANT yhrm_purger) is recorded on the run and in the
--     platform audit at start and end; saas.purge_role_status() lets the job refuse to run when the owner or the
--     session role is a superuser (a superuser is a member of every role, so the D9 window would be meaningless)
--     and warn when yhrm_purger is still granted after the purge.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

COMMENT ON FUNCTION sys.purge_bypass(uuid) IS
  'D9 tenant purge bypass (DESIGN §3.7): true only when app.purge_tenant_id = p_tenant AND current_user is a member of '
  'yhrm_purger. Append-only / immutability triggers allow DELETE (never UPDATE) when true. The purge job requires '
  'saas.tenant.state = TERMINATED (retention over) and purge_due_at passed and no TENANT legal hold (checked by the '
  'job and by saas.purge_tenant_rows; D-dev2-06).';

INSERT INTO saas.tenant_data_policy (table_name, exportable, purgeable, reason) VALUES
  ('saas.operator_access_log', true, false,
   'Vendor record: audit of operator access (BRD P8, US-SAAS-019); kept RETENTION.OPERATOR_ACCESS_LOG_YEARS [verify-legal], none set = kept'),
  ('saas.support_grant',       true, false,
   'Vendor record: support grants referenced by the operator access log (D-dev2-07) [verify-legal]')
ON CONFLICT (table_name) DO UPDATE SET exportable = EXCLUDED.exportable, purgeable = EXCLUDED.purgeable,
  reason = EXCLUDED.reason;

ALTER TABLE saas.tenant_purge_run ADD COLUMN window_ticket text;
COMMENT ON COLUMN saas.tenant_purge_run.window_ticket IS
  'pii:P0 change ticket of the purge window (GRANT yhrm_purger TO yhrm_owner, two-person), given at approval';

-- What the purge job checks before and after a run. current_user inside this definer function is the owner role
-- (yhrm_owner) the purge functions run as; session_user is the login of the platform pool.
CREATE OR REPLACE FUNCTION saas.purge_role_status()
RETURNS TABLE (owner_role text, owner_superuser boolean, session_role text, session_superuser boolean,
               purger_granted boolean)
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = pg_catalog, pg_temp
AS $$
  SELECT current_user::text,
         coalesce((SELECT r.rolsuper FROM pg_roles r WHERE r.rolname = current_user), false),
         session_user::text,
         coalesce((SELECT r.rolsuper FROM pg_roles r WHERE r.rolname = session_user), false),
         pg_has_role(current_user, 'yhrm_purger', 'MEMBER')
$$;
COMMENT ON FUNCTION saas.purge_role_status() IS
  'D-dev2-11: the roles of the purge (owner, session), whether either is a superuser (the job refuses) and whether '
  'the purge window (yhrm_purger) is open (the job warns when it is still open after the purge).';
REVOKE ALL ON FUNCTION saas.purge_role_status() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.purge_role_status() TO yhrm_platform;
