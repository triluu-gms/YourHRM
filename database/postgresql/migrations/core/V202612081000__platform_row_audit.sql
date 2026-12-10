-- audit: operator back-office writes to tenant rows (saas.subscription, saas.entitlement, ...) are row-audited
-- (V202612071800 attached the triggers and granted INSERT). audit.audit_event forces RLS and its tenant policy only
-- targets yhrm_app, so the platform role also needs an INSERT policy. It may write only rows attributed to an
-- operator (app.operator_id, set by PlatformContext.callAsOperator): unattended platform work cannot write a
-- tenant's audit trail.
SET lock_timeout = '3s';

DROP POLICY IF EXISTS platform_operator_insert ON audit.audit_event;
CREATE POLICY platform_operator_insert ON audit.audit_event FOR INSERT TO yhrm_platform
  WITH CHECK (actor_type = 'OPERATOR' AND operator_id IS NOT NULL);
