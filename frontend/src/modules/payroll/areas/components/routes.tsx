import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { ComponentsPage } from './ComponentsPage';
import { ComponentDetailPage } from './ComponentDetailPage';
import './i18n';

/** Pay component catalogue (BR-PAY-001/002). Paths match `menu.ts` (`pay-components`). */
export const componentsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/components',
  beforeLoad: requirePermission(P.COMPONENT_VIEW),
  component: ComponentsPage,
});

export const componentDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/components/$componentId',
  beforeLoad: requirePermission(P.COMPONENT_VIEW),
  component: function ComponentDetailRoute() {
    return <ComponentDetailPage componentId={componentDetailRoute.useParams().componentId} />;
  },
});

export const componentsRoutes: AnyRoute[] = [componentsRoute, componentDetailRoute];
