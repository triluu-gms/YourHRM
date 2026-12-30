import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { MassChangesPage } from './MassChangesPage';
import { MassChangeDetailPage } from './MassChangeDetailPage';
import { GradeProgressionPage } from './GradeProgressionPage';
import { MssDelegationsPage, MssTeamPage } from './MssPages';

/** Dev1 ppl-p2: mass change / reorg runs (036/039), grade step (042), MSS (121/122). */
export const massChangesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/mass-changes',
  beforeLoad: requirePermission(P.MASS_CHANGE_MANAGE),
  component: MassChangesPage,
});
export const massChangeDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/mass-changes/$batchId',
  beforeLoad: requirePermission(P.MASS_CHANGE_MANAGE),
  component: function MassChangeDetailRoute() {
    return <MassChangeDetailPage batchId={massChangeDetailRoute.useParams().batchId} />;
  },
});
export const gradeProgressionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/grade-progression',
  beforeLoad: requirePermission(P.GRADE_PROGRESSION_VIEW),
  component: GradeProgressionPage,
});
export const mssTeamRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/mss/team',
  beforeLoad: requirePermission(P.MSS_TEAM_VIEW),
  component: MssTeamPage,
});
export const mssDelegationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/mss/delegations',
  beforeLoad: requirePermission(P.MSS_DELEGATION_MANAGE),
  component: MssDelegationsPage,
});

export const organisationRoutes = [massChangesRoute, massChangeDetailRoute, gradeProgressionRoute, mssTeamRoute, mssDelegationsRoute];
