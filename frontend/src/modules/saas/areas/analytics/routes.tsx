import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { AnalyticsPage } from './AnalyticsPage';
import './i18n';

/** Reports and analytics (Phase 2): one page, each tab gated by its own permission. Path matches `index.ts`. */
export const analyticsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/analytics',
  beforeLoad: requirePermission(P.DASHBOARD_VIEW, P.REPORT_DESIGN_CREATE, P.ANALYTICS_VIEW),
  component: AnalyticsPage,
});

export const analyticsRouteList: AnyRoute[] = [analyticsRoute];
