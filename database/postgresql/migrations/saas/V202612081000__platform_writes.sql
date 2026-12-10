-- saas: operator back-office (yhrm_platform) writes for pack authoring and platform events.
-- The platform role writes SaaS events to saas.outbox_event in the transaction of its change (ADR-0028): saas.LegalParameterPackPublished (global, tenant_id = sys.global_tenant_id(), P10 step 4) and
-- saas.EntitlementsChanged (one row per tenant whose subscription or entitlements an operator changed, BR-SAAS-008).
-- Append only: no SELECT/UPDATE for the platform role, the relay keeps marking rows published.
SET lock_timeout = '3s';

GRANT INSERT ON saas.outbox_event TO yhrm_platform;

DROP POLICY IF EXISTS platform_insert ON saas.outbox_event;
CREATE POLICY platform_insert ON saas.outbox_event FOR INSERT TO yhrm_platform WITH CHECK (true);

-- Pack authoring: a wrong value of a DRAFT pack is removed, not only corrected (US-SAAS-031). The immutability
-- trigger still refuses any change, DELETE included, once the pack left DRAFT / IN_TEST.
GRANT DELETE ON saas.legal_param_value, saas.legal_param_table_row TO yhrm_platform;
