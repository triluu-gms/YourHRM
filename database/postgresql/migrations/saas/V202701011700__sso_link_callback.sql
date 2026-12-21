-- saas: Keycloak's first-broker-login callback (D-dev3-15, BR-SAAS-040/041). Keycloak asks the backend which existing
-- user a first SSO sign-in belongs to and names only the broker alias (unique platform-wide). The backend finds the
-- tenant of that alias through the platform pool before it binds the tenant: yhrm_platform may read the two columns
-- that map an alias to its tenant, nothing else of the connection.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE POLICY platform_broker_lookup ON saas.identity_provider_config FOR SELECT TO yhrm_platform USING (true);
GRANT SELECT (tenant_id, broker_alias) ON saas.identity_provider_config TO yhrm_platform;
