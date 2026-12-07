import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { SettlementsPage } from './SettlementsPage';
import { SettlementDetailPage } from './SettlementDetailPage';
import './i18n';

/** Final settlements on termination (US-PAY-087/088). Paths match `menu.ts`. */
export const settlementsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/final-settlements',
  beforeLoad: requirePermission(P.SETTLEMENT_VIEW),
  component: SettlementsPage,
});

export const settlementDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/final-settlements/$settlementId',
  beforeLoad: requirePermission(P.SETTLEMENT_VIEW),
  component: function SettlementDetailRoute() {
    return <SettlementDetailPage settlementId={settlementDetailRoute.useParams().settlementId} />;
  },
});

export const settlementRoutes: AnyRoute[] = [settlementsRoute, settlementDetailRoute];
