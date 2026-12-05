import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { OpeningBalancesPage } from './OpeningBalancesPage';
import { GoldenPackPage } from './GoldenPackPage';
import { RetentionPage } from './RetentionPage';
import './i18n';

/** Go-live of payroll (EP-PAY-12/13). Paths match `menu.ts`. */
export const openingBalancesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/opening-balances',
  beforeLoad: requirePermission(P.OPENING_LOAD),
  component: OpeningBalancesPage,
});

export const goldenPackRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/golden-pack',
  beforeLoad: requirePermission(P.GOLDEN_VERIFY),
  component: GoldenPackPage,
});

export const retentionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/retention',
  beforeLoad: requirePermission(P.RETENTION_VIEW),
  component: RetentionPage,
});

export const goLiveRoutes: AnyRoute[] = [openingBalancesRoute, goldenPackRoute, retentionRoute];
