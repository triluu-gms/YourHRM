import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { DisciplineCasesPage, RewardsPage } from './DisciplinePages';

/** Discipline (BR-PPL-080..084) and rewards (BR-PPL-085), Dev3 ppl-p2. */
export const disciplineCasesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/discipline',
  beforeLoad: requirePermission(P.DISCIPLINE_VIEW),
  component: DisciplineCasesPage,
});

export const rewardsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/rewards',
  beforeLoad: requirePermission(P.REWARD_VIEW),
  component: RewardsPage,
});

export const disciplineRoutes = [disciplineCasesRoute, rewardsRoute];
