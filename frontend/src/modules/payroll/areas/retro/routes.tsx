import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { RetroPage } from './RetroPage';
import './i18n';

/** Retro pay cases and report (EP-PAY-08). Path matches `menu.ts`. */
export const retroRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/retro',
  beforeLoad: requirePermission(P.RUN_VIEW),
  component: RetroPage,
});

export const retroRoutes: AnyRoute[] = [retroRoute];
