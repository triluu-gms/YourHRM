import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { LoansPage } from './LoansPage';
import { DeductionOrdersPage } from './DeductionOrdersPage';
import './i18n';

/** Loans, advances and deduction orders (US-PAY-089..092). Paths match `menu.ts`. */
export const loansRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/loans',
  beforeLoad: requirePermission(P.LOAN_VIEW),
  component: LoansPage,
});

export const deductionOrdersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/deduction-orders',
  beforeLoad: requirePermission(P.DEDUCTION_VIEW),
  component: DeductionOrdersPage,
});

export const loansRoutes: AnyRoute[] = [loansRoute, deductionOrdersRoute];
