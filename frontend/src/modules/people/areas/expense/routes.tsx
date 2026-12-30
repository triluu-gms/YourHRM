import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ExpenseClaimsPage } from './ExpenseClaimsPage';
import { ExpenseConfigPage } from './ExpenseConfigPage';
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

/** Expense types and policy limits (BR-PPL-110/112), Dev2 p2c. */
export const expenseConfigRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/expense-config',
  beforeLoad: requirePermission(P.EXPENSE_CONFIG),
  component: ExpenseConfigPage,
});

export const expenseRoutes = [expenseClaimsRoute, expenseExportRoute, myExpensesRoute, expenseConfigRoute];
