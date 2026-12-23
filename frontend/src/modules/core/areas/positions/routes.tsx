import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { PositionsPage } from './PositionsPage';
import { HeadcountProposalsPage } from './HeadcountProposalsPage';

/** Positions and headcount (BR-CORE-022..024). The path is linked from `menu.ts`; keep it. */
export const positionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/positions',
  beforeLoad: requirePermission(P.POSITION_VIEW),
  component: PositionsPage,
});

/** CORE-P2-08: headcount change proposals from approved staffing plans; `$proposalId` opens one (notification link). */
export const headcountProposalsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/positions/headcount-proposals',
  beforeLoad: requirePermission(P.POSITION_VIEW),
  component: () => <HeadcountProposalsPage />,
});

export const headcountProposalRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/positions/headcount-proposals/$proposalId',
  beforeLoad: requirePermission(P.POSITION_VIEW),
  component: function HeadcountProposalRoute() {
    return <HeadcountProposalsPage proposalId={headcountProposalRoute.useParams().proposalId} />;
  },
});

export const positionsRoutes = [positionsRoute, headcountProposalsRoute, headcountProposalRoute];
