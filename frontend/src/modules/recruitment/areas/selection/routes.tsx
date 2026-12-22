import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { RecruitmentPermissions as P } from '../../permissions';
import './i18n';
import { MyInterviewPage, MyInterviewsPage } from './MyInterviewsPage';
import { OfferDetailPage } from './OfferPages';
import { ApplicationSelectionPage } from './ApplicationSelectionPage';
import { SelectionReportsPage } from './SelectionReportsPage';

export const myInterviewsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/my-interviews',
  beforeLoad: requirePermission(P.SCORECARD_SUBMIT),
  component: MyInterviewsPage,
});

export const myInterviewRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/my-interviews/$interviewId',
  beforeLoad: requirePermission(P.SCORECARD_SUBMIT),
  component: function MyInterviewRoute() {
    return <MyInterviewPage interviewId={myInterviewRoute.useParams().interviewId} />;
  },
});

export const applicationSelectionRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/applications/$applicationId/selection',
  beforeLoad: requirePermission(P.INTERVIEW_VIEW, P.ASSESSMENT_VIEW, P.OFFER_VIEW),
  component: function ApplicationSelectionRoute() {
    return <ApplicationSelectionPage applicationId={applicationSelectionRoute.useParams().applicationId} />;
  },
});

export const offerDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/offers/$offerId',
  beforeLoad: requirePermission(P.OFFER_VIEW),
  component: function OfferDetailRoute() {
    return <OfferDetailPage offerId={offerDetailRoute.useParams().offerId} />;
  },
});

export const selectionReportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/selection-reports',
  beforeLoad: requirePermission(P.SELECTION_REPORT_VIEW),
  component: SelectionReportsPage,
});

/** Routes of the recruitment area 'selection' (Dev3). Paths start with /recruitment/. */
export const selectionRoutes: AnyRoute[] = [
  myInterviewsRoute,
  myInterviewRoute,
  applicationSelectionRoute,
  offerDetailRoute,
  selectionReportsRoute,
];
