import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { PayGroupsPage } from './PayGroupsPage';
import { PayGroupDetailPage } from './PayGroupDetailPage';
import { AssignmentRulesPage } from './AssignmentRulesPage';
import { AssignmentsPage } from './AssignmentsPage';
import './i18n';

/** Pay groups, calendars and assignment (BR-PAY-008/009/085). Paths match `menu.ts`. */
export const payGroupsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-groups',
  beforeLoad: requirePermission(P.PAYGROUP_VIEW),
  component: PayGroupsPage,
});

export const payGroupDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-groups/$payGroupId',
  beforeLoad: requirePermission(P.PAYGROUP_VIEW),
  component: function PayGroupDetailRoute() {
    return <PayGroupDetailPage payGroupId={payGroupDetailRoute.useParams().payGroupId} />;
  },
});

export const assignmentRulesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-group-rules',
  beforeLoad: requirePermission(P.PAYGROUP_VIEW),
  component: AssignmentRulesPage,
});

export const assignmentsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/pay-group-assignments',
  beforeLoad: requirePermission(P.PAYGROUP_VIEW),
  component: AssignmentsPage,
});

export const payGroupsRoutes: AnyRoute[] = [payGroupsRoute, payGroupDetailRoute, assignmentRulesRoute, assignmentsRoute];
