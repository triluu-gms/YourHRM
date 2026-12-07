import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { InputsPage } from './InputsPage';
import './i18n';

/** Variable inputs per pay period (BR-PAY-010). Path matches `menu.ts`. */
export const inputsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/inputs',
  beforeLoad: requirePermission(P.INPUT_VIEW),
  component: InputsPage,
});

export const inputsRoutes: AnyRoute[] = [inputsRoute];
