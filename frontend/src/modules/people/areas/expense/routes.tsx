import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ExpenseClaimsPage } from './ExpenseClaimsPage';
import { ExpenseExportPage } from './ExpenseExportPage';
import { MyExpensesPage } from './MyExpensesPage';
import './i18n';

export const expenseClaimsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/expense-claims',
  beforeLoad: requirePermission(P.EXPENSE_VIEW),
  component: ExpenseClaimsPage,
});
export const expenseExportRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/expense-exports',
  beforeLoad: requirePermission(P.EXPENSE_EXPORT),
  component: ExpenseExportPage,
});
export const myExpensesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/expenses',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyExpensesPage,
});

export const expenseRoutes = [expenseClaimsRoute, expenseExportRoute, myExpensesRoute];
