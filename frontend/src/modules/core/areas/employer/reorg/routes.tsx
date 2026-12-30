import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../../permissions';
import { ReorgPackagesPage } from './ReorgPackagesPage';
import { ReorgPackageDetailPage } from './ReorgPackageDetailPage';
import { OrgChartPage } from './OrgChartPage';

/** Restructuring packages (BR-CORE-013..015) and the org chart (BR-CORE-016). Paths are linked from `menu.ts`. */
export const reorgPackagesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/reorg-packages',
  beforeLoad: requirePermission(P.REORG_VIEW),
  component: ReorgPackagesPage,
});
export const reorgPackageDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/reorg-packages/$packageId',
  beforeLoad: requirePermission(P.REORG_VIEW),
  component: function ReorgPackageDetailRoute() {
    return <ReorgPackageDetailPage packageId={reorgPackageDetailRoute.useParams().packageId} />;
  },
});
export const orgChartRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/org-chart',
  beforeLoad: requirePermission(P.ORG_CHART_VIEW),
  component: OrgChartPage,
});

export const reorgRoutes = [reorgPackagesRoute, reorgPackageDetailRoute, orgChartRoute];
