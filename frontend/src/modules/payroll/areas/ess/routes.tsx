import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { MyPayslipsPage } from './MyPayslipsPage';
import { MyTaxPage } from './MyTaxPage';
import { MyLoansPage } from './MyLoansPage';
import './i18n';

/**
 * Payroll self-service pages, in the admin shell under the `me` workspace until the ESS shell exists. The employee is
 * always the caller (SELF scope); no ids in the paths. Paths match `menu.ts`.
 */
export const myPayslipsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/me/payslips',
  beforeLoad: requirePermission(P.PAYSLIP_SELF),
  component: MyPayslipsPage,
});

export const myTaxRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/me/tax',
  beforeLoad: requirePermission(P.PIT_SELF),
  component: MyTaxPage,
});

export const myLoansRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/me/loans',
  beforeLoad: requirePermission(P.LOAN_SELF),
  component: MyLoansPage,
});

export const payEssRoutes: AnyRoute[] = [myPayslipsRoute, myTaxRoute, myLoansRoute];
