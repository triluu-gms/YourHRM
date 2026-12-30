import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { AppraisalCyclesPage } from './AppraisalCyclesPage';
import { AppraisalCycleDetailPage } from './AppraisalCycleDetailPage';
import { AppraisalTemplatesPage } from './AppraisalTemplatesPage';
import { KpiLibraryPage } from './KpiLibraryPage';
import { TeamAppraisalsPage } from './TeamAppraisalsPage';
import { AppraisalDetailPage, MyAppraisalDetailPage } from './AppraisalDetailPage';
import { MyAppraisalsPage } from './MyAppraisalsPage';
import { MyPeerReviewPage, MyPeerReviewsPage } from './PeerReviewPages';
import { APPRAISAL_READ } from './api';
import './i18n';

export const appraisalCyclesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/appraisal-cycles',
  beforeLoad: requirePermission(P.APPRAISAL_VIEW),
  component: AppraisalCyclesPage,
});
export const appraisalCycleDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/appraisal-cycles/$cycleId',
  beforeLoad: requirePermission(P.APPRAISAL_VIEW),
  component: function AppraisalCycleDetailRoute() {
    return <AppraisalCycleDetailPage cycleId={appraisalCycleDetailRoute.useParams().cycleId} />;
  },
});
export const appraisalTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/appraisal-templates',
  beforeLoad: requirePermission(P.APPRAISAL_VIEW),
  component: AppraisalTemplatesPage,
});
/** PPL-P2C-05: the KPI library is read with any of the four appraisal permissions. */
export const kpiLibraryRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/kpis',
  beforeLoad: requirePermission(...APPRAISAL_READ),
  component: KpiLibraryPage,
});
export const teamAppraisalsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/mss/appraisals',
  beforeLoad: requirePermission(P.APPRAISAL_REVIEW),
  component: TeamAppraisalsPage,
});
export const appraisalDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/appraisals/$appraisalId',
  beforeLoad: requirePermission(...APPRAISAL_READ),
  component: function AppraisalDetailRoute() {
    return <AppraisalDetailPage appraisalId={appraisalDetailRoute.useParams().appraisalId} />;
  },
});
export const myAppraisalsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/appraisals',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyAppraisalsPage,
});
export const myAppraisalDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/appraisals/$appraisalId',
  beforeLoad: requirePermission(P.ESS_REQUEST),
  component: function MyAppraisalDetailRoute() {
    return <MyAppraisalDetailPage appraisalId={myAppraisalDetailRoute.useParams().appraisalId} />;
  },
});

/** PPL-P2C-06: the peer reviews asked of me and one of them. */
export const myPeerReviewsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/peer-reviews',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyPeerReviewsPage,
});
export const myPeerReviewRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/peer-reviews/$reviewId',
  beforeLoad: requirePermission(P.ESS_REQUEST),
  component: function MyPeerReviewRoute() {
    return <MyPeerReviewPage reviewId={myPeerReviewRoute.useParams().reviewId} />;
  },
});

export const appraisalRoutes = [
  appraisalCyclesRoute,
  appraisalCycleDetailRoute,
  appraisalTemplatesRoute,
  kpiLibraryRoute,
  teamAppraisalsRoute,
  appraisalDetailRoute,
  myAppraisalsRoute,
  myAppraisalDetailRoute,
  myPeerReviewsRoute,
  myPeerReviewRoute,
];
