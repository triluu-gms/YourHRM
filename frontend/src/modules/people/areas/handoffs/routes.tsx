import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { HireHandoffsPage } from './HireHandoffsPage';
import './i18n';

/** Recruitment hand-offs (BR-PPL-050..053, P2C). */
export const hireHandoffsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/hire-handoffs',
  beforeLoad: requirePermission(P.EMPLOYMENT_CREATE),
  component: HireHandoffsPage,
});

export const handoffsRoutes = [hireHandoffsRoute];
