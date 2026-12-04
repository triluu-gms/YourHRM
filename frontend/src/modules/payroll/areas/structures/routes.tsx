import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { StructuresPage } from './StructuresPage';
import { StructureDetailPage } from './StructureDetailPage';
import { PayScalesPage } from './PayScalesPage';
import { PayScaleDetailPage } from './PayScaleDetailPage';
import { GradeBandsPage } from './GradeBandsPage';
import './i18n';

/** Salary structures, pay scales, grade bands (BR-PAY-007). Paths match `menu.ts`. */
export const structuresRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/salary-structures',
  beforeLoad: requirePermission(P.COMPENSATION_VIEW),
  component: StructuresPage,
});

export const structureDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/salary-structures/$structureId',
  beforeLoad: requirePermission(P.COMPENSATION_VIEW),
  component: function StructureDetailRoute() {
    return <StructureDetailPage structureId={structureDetailRoute.useParams().structureId} />;
  },
});

export const payScalesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-scales',
  beforeLoad: requirePermission(P.COMPENSATION_VIEW),
  component: PayScalesPage,
});

export const payScaleDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-scales/$scaleId',
  beforeLoad: requirePermission(P.COMPENSATION_VIEW),
  component: function PayScaleDetailRoute() {
    return <PayScaleDetailPage scaleId={payScaleDetailRoute.useParams().scaleId} />;
  },
});

export const gradeBandsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/grade-bands',
  beforeLoad: requirePermission(P.COMPENSATION_VIEW),
  component: GradeBandsPage,
});

export const structuresRoutes: AnyRoute[] = [structuresRoute, structureDetailRoute, payScalesRoute, payScaleDetailRoute, gradeBandsRoute];
