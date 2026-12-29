import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { platformRoute } from '../../shell';
import { requirePlatformRole } from './session';
import { ConsoleRoles } from './common';
import { ConsoleHomePage } from './home/ConsoleHomePage';
import { TenantCataloguePage } from './tenants/TenantCataloguePage';
import { ProvisionTenantPage } from './tenants/ProvisionTenantPage';
import { ProvisioningRunPage } from './tenants/ProvisioningRunPage';
import { TenantDetailPage } from './tenants/TenantDetailPage';
import { JobsPage } from './ops/JobsPage';
import { MaintenancePage } from './ops/MaintenancePage';
import { TenantOpsPage } from './ops/TenantOpsPage';
import { NoticesPage } from './ops/NoticesPage';
import { TranslationsPage } from './ops/TranslationsPage';
import { LifecycleOpsPage } from './lifecycle/LifecycleOpsPage';
import { TierMovesPage } from './tiers/TierMovesPage';
import './i18n';

/** Console routes under `/platform`. Paths match `index.ts` (menu); roles match the backend's `@RequiresPlatformRole`. */
export const consoleHomeRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/',
  component: ConsoleHomePage,
});

export const tenantCatalogueRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/tenants',
  beforeLoad: requirePlatformRole(...ConsoleRoles.CATALOGUE),
  component: TenantCataloguePage,
});

export const provisionTenantRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/tenants/new',
  beforeLoad: requirePlatformRole(...ConsoleRoles.COMMERCIAL),
  component: ProvisionTenantPage,
});

export const provisioningRunRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/tenants/runs/$runId',
  beforeLoad: requirePlatformRole(...ConsoleRoles.TENANT_VIEW),
  component: ProvisioningRunPage,
});

export const tenantDetailRoute = createRoute({
  getParentRoute: () => platformRoute,
  path: '/tenants/$tenantId',
  validateSearch: z.object({ tab: z.string().optional() }),
  beforeLoad: requirePlatformRole(...ConsoleRoles.TENANT_VIEW),
  component: TenantDetailPage,
});

const opsRoute = (path: string, component: () => React.ReactNode) =>
  createRoute({
    getParentRoute: () => platformRoute,
    path,
    beforeLoad: requirePlatformRole(...ConsoleRoles.OPS),
    component,
  });

export const jobsRoute = opsRoute('/ops/jobs', JobsPage);
export const maintenanceRoute = opsRoute('/ops/maintenance', MaintenancePage);
export const tenantOpsRoute = opsRoute('/ops/tenants', TenantOpsPage);
export const noticesRoute = opsRoute('/ops/notices', NoticesPage);
export const translationsRoute = opsRoute('/ops/translations', TranslationsPage);
export const lifecycleOpsRoute = opsRoute('/ops/lifecycle', LifecycleOpsPage);
export const tierMovesRoute = opsRoute('/ops/tier-moves', TierMovesPage);

export const consoleRouteList: AnyRoute[] = [
  consoleHomeRoute,
  tenantCatalogueRoute,
  provisionTenantRoute,
  provisioningRunRoute,
  tenantDetailRoute,
  jobsRoute,
  maintenanceRoute,
  tenantOpsRoute,
  noticesRoute,
  translationsRoute,
  lifecycleOpsRoute,
  tierMovesRoute,
];
