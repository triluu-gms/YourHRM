import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { AdvancesPage, MyAdvancesPage } from './AdvancesPage';
import './i18n';

/** Salary advances (BR-PAY-090): C&B page and the ESS page. Paths match `menu.ts`. */
export const advancesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/advances',
  beforeLoad: requirePermission(P.ADVANCE_VIEW),
  component: AdvancesPage,
});

export const myAdvancesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/me/advances',
  beforeLoad: requirePermission(P.ADVANCE_SELF),
  component: MyAdvancesPage,
});

export const advancesRoutes: AnyRoute[] = [advancesRoute, myAdvancesRoute];
