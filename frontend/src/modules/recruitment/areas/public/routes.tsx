import { createRoute } from '@tanstack/react-router';
import { rootRoute } from '@/shared/routing';
import { CareerSitePage } from './CareerSitePage';
import { CareerJobPage } from './CareerJobPage';
import { CandidatePortalPage } from './CandidatePortalPage';
import './i18n';

/** Public career site (BR-REC-014): outside the admin shell, no session. */
export const careerSiteRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/careers',
  component: CareerSitePage,
});

export const careerJobRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/careers/jobs/$jobId',
  component: function CareerJob() {
    const { jobId } = careerJobRoute.useParams();
    return <CareerJobPage jobId={jobId} />;
  },
});

/** Candidate portal (`/candidate-portal#<signed link>`): no session, the link in the fragment. */
export const candidatePortalRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/candidate-portal',
  component: () => <CandidatePortalPage />,
});

export const recruitmentPublicRoutes = [careerSiteRoute, careerJobRoute, candidatePortalRoute];
