import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { PaymentMethodsPage } from './PaymentMethodsPage';
import './i18n';

/** Payment methods of employees (BR-PAY-111). Path matches `menu.ts`. */
export const paymentMethodsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/payment-methods',
  beforeLoad: requirePermission(P.PAYMENT_METHOD_VIEW),
  component: PaymentMethodsPage,
});

export const paymentMethodsRoutes: AnyRoute[] = [paymentMethodsRoute];
