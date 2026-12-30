import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { RecruitmentPermissions as P } from '../../permissions';
import { PreboardingPage } from './PreboardingPage';
import { HandoffsPage } from './HandoffsPage';
import { ReferralsPage } from './ReferralsPage';
import { MyReferralsPage } from './MyReferralsPage';
import { InternalBoardPage } from './InternalBoardPage';
import { CostsPage } from './CostsPage';
import { HiringReportsPage } from './HiringReportsPage';
import { CandidatePrivacyPage } from './CandidatePrivacyPage';
import './i18n';

export const preboardingRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/applications/$applicationId/preboarding',
  beforeLoad: requirePermission(P.PREBOARDING_VIEW),
  component: function PreboardingRoute() {
    return <PreboardingPage applicationId={preboardingRoute.useParams().applicationId} />;
  },
});

const handoffsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/hire-handoffs',
  beforeLoad: requirePermission(P.HIRE_VIEW),
  component: HandoffsPage,
});

const referralsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/referrals',
  beforeLoad: requirePermission(P.REFERRAL_VIEW, P.REFERRAL_PROGRAM_VIEW),
  component: ReferralsPage,
});

const myReferralsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/my-referrals',
  beforeLoad: requirePermission(P.REFERRAL_SUBMIT),
  component: MyReferralsPage,
});

const internalBoardRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/internal-board',
  beforeLoad: requirePermission(P.INTERNAL_BOARD_SELF),
  component: InternalBoardPage,
});

const costsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/costs',
  beforeLoad: requirePermission(P.COST_VIEW),
  component: CostsPage,
});

const reportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/hiring-reports',
  beforeLoad: requirePermission(P.HIRING_REPORT_VIEW),
  component: HiringReportsPage,
});

const privacyRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/candidate-privacy',
  beforeLoad: requirePermission(P.PRIVACY_VIEW),
  component: CandidatePrivacyPage,
});

/** Routes of the recruitment area 'hiring' (Dev4). Paths start with /recruitment/. */
export const hiringRoutes: AnyRoute[] = [
  preboardingRoute,
  handoffsRoute,
  referralsRoute,
  myReferralsRoute,
  internalBoardRoute,
  costsRoute,
  reportsRoute,
  privacyRoute,
];
