import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { PoliciesPage } from './PoliciesPage';
import './i18n';

/** `/attendance/policies` — policy sets and assignments (BR-ATT-083, Dev3 ta-p2). */
export const policiesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/policies',
  beforeLoad: requirePermission(P.POLICY_VIEW),
  component: PoliciesPage,
});

export const policyRoutes: AnyRoute[] = [policiesRoute];
