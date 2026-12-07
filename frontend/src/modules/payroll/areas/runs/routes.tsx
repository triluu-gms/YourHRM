import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { RunsPage } from './RunsPage';
import { RunDetailPage } from './RunDetailPage';
import { SimulationPage } from './SimulationPage';
import './i18n';

/** Payroll runs and the payslip simulation (BR-PAY-011..020, US-PAY-043). Paths match `menu.ts`. */
export const runsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/runs',
  beforeLoad: requirePermission(P.RUN_VIEW),
  component: RunsPage,
});

export const runDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/runs/$runId',
  beforeLoad: requirePermission(P.RUN_VIEW),
  component: function RunDetailRoute() {
    return <RunDetailPage runId={runDetailRoute.useParams().runId} />;
  },
});

export const simulationRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/simulation',
  beforeLoad: requirePermission(P.SIMULATION_RUN),
  component: SimulationPage,
});

export const runsRoutes: AnyRoute[] = [runsRoute, runDetailRoute, simulationRoute];
