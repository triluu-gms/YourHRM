import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { SeparationsListPage } from './SeparationsListPage';
import { SeparationDetailPage } from './SeparationDetailPage';
import { PostSeparationListPage } from './PostSeparation';
import { MyExitInterviewPage } from './MyExitInterviewPage';

/** Separations (US-PPL-060..067). The profile tab and header actions live in `tabs.tsx` / `ProfileActions.tsx`. */
export const separationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/separations',
  beforeLoad: requirePermission(P.SEPARATION_VIEW),
  component: SeparationsListPage,
});

export const separationDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/separations/$separationId',
  beforeLoad: requirePermission(P.SEPARATION_VIEW),
  component: function SeparationDetailRoute() {
    return <SeparationDetailPage separationId={separationDetailRoute.useParams().separationId} />;
  },
});

/** HR work list of open post-separation obligations (BR-PPL-076). */
export const postSeparationRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/post-separation',
  beforeLoad: requirePermission(P.POST_SEPARATION_VIEW),
  component: PostSeparationListPage,
});

/** ESS: the leaver's exit interview (BR-PPL-062). */
export const myExitInterviewRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/exit-interview',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyExitInterviewPage,
});

export const separationRoutes = [separationsRoute, separationDetailRoute, postSeparationRoute, myExitInterviewRoute];
