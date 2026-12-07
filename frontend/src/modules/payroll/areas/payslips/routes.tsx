import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { PayslipsPage } from './PayslipsPage';
import './i18n';

/** Payslips of approved runs (US-PAY-093..097). Path matches `menu.ts`. */
export const payslipsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/payslips',
  beforeLoad: requirePermission(P.PAYSLIP_VIEW),
  component: PayslipsPage,
});

export const payslipsRoutes: AnyRoute[] = [payslipsRoute];
