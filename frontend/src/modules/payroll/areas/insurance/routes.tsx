import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { SiHistoryPage } from './SiHistoryPage';
import { SiDeclarationsPage } from './SiDeclarationsPage';
import './i18n';

/** Mandatory insurance: contribution history (US-PAY-064) and VSS declarations / C12 (BR-PAY-047). Paths match `menu.ts`. */
export const siHistoryRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/si-contributions',
  beforeLoad: requirePermission(P.SI_VIEW),
  component: SiHistoryPage,
});

export const siDeclarationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/si-declarations',
  beforeLoad: requirePermission(P.SI_DECLARATION),
  component: SiDeclarationsPage,
});

export const insuranceRoutes: AnyRoute[] = [siHistoryRoute, siDeclarationsRoute];
