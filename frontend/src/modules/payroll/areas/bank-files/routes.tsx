import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { TemplatesPage } from './TemplatesPage';
import { BankFilesPage } from './BankFilesPage';
import './i18n';

/** Bank file templates and payment files (US-PAY-099/100). Paths match `menu.ts`. */
export const bankTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/bank-file-templates',
  beforeLoad: requirePermission(P.BANKFILE_VIEW),
  component: TemplatesPage,
});

export const bankFilesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/bank-files',
  beforeLoad: requirePermission(P.BANKFILE_GENERATE),
  component: BankFilesPage,
});

export const bankFilesRoutes: AnyRoute[] = [bankTemplatesRoute, bankFilesRoute];
