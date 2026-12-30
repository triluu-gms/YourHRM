import { createRoute } from '@tanstack/react-router';
import { adminRoute, rootRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { PreboardingListPage } from './PreboardingListPage';
import { PreboardingPortalPage } from './PreboardingPortalPage';

/** HR side of the pre-hire portal (BR-PPL-061, Dev3 ppl-p2). */
export const preboardingListRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/preboarding',
  beforeLoad: requirePermission(P.PREBOARDING_VIEW),
  component: PreboardingListPage,
});

/** Public portal of the new hire: outside the admin shell, no session (`/preboarding#<token>`). */
export const preboardingPortalRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/preboarding',
  component: () => <PreboardingPortalPage />,
});

export const preboardingRoutes = [preboardingListRoute];
export const preboardingPublicRoutes = [preboardingPortalRoute];
