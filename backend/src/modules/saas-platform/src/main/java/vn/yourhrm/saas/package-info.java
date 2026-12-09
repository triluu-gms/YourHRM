/**
 * SaaS Platform module (BRD 06-saas-platform, schema {@code saas}). First slice: the Legal Parameter Service
 * (ADR-0010 / ADR-0025, PR-06), its runtime read side ({@code getParam(key, scope, asOf)}) and the tenant overrides
 * (US-SAAS-034). Connects with its own pool and login role {@code yhrm_app_saas} (ADR-0021). Depends on
 * {@code shared/*} only and never on Core (architecture-overview §3); only {@code vn.yourhrm.saas.api} is visible to
 * other modules.
 */
@ApplicationModule(displayName = "SaaS Platform")
package vn.yourhrm.saas;

import org.springframework.modulith.ApplicationModule;
