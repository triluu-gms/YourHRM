import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { CaseDetailPage } from './CaseDetailPage';
import { DisciplineCasesPage, RewardsPage } from './DisciplinePages';
import { LiabilitiesPage, LiabilityDetailPage } from './LiabilityPages';
import { WorkSuspensionsPage } from './WorkSuspensions';

/** Discipline (BR-PPL-080..084) and rewards (BR-PPL-085), Dev3 ppl-p2. */
export const disciplineCasesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/discipline',
  beforeLoad: requirePermission(P.DISCIPLINE_VIEW),
  component: DisciplineCasesPage,
});

/** One case step by step, with its work suspensions and liabilities (BR-PPL-080..084), Dev2 p2c. */
export const disciplineCaseRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/discipline/$caseId',
  beforeLoad: requirePermission(P.DISCIPLINE_VIEW),
  component: function DisciplineCaseRoute() {
    return <CaseDetailPage caseId={disciplineCaseRoute.useParams().caseId} />;
  },
});

export const rewardsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/rewards',
  beforeLoad: requirePermission(P.REWARD_VIEW),
  component: RewardsPage,
});

/** Material liability (BR-PPL-083), Dev2 p2c. */
export const liabilitiesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/liabilities',
  beforeLoad: requirePermission(P.LIABILITY_VIEW),
  component: LiabilitiesPage,
});

export const liabilityDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/liabilities/$liabilityId',
  beforeLoad: requirePermission(P.LIABILITY_VIEW),
  component: function LiabilityDetailRoute() {
    return <LiabilityDetailPage liabilityId={liabilityDetailRoute.useParams().liabilityId} />;
  },
});

/** Work suspensions tenant-wide (BR-PPL-082), P2C Dev8 gap 1. */
export const workSuspensionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/work-suspensions',
  beforeLoad: requirePermission(P.DISCIPLINE_VIEW),
  component: WorkSuspensionsPage,
});

export const disciplineRoutes = [disciplineCasesRoute, disciplineCaseRoute, rewardsRoute, liabilitiesRoute, liabilityDetailRoute, workSuspensionsRoute];
