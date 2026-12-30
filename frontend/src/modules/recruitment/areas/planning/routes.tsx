import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { RecruitmentPermissions as P } from '../../permissions';
import { PlansPage } from './PlansPage';
import { PlanDetailPage } from './PlanDetailPage';
import { RequisitionsPage } from './RequisitionsPage';
import { RequisitionDetailPage } from './RequisitionDetailPage';
import { OpeningsPage } from './OpeningsPage';
import { OpeningDetailPage } from './OpeningDetailPage';
import { PlanningReportsPage } from './PlanningReportsPage';
import './i18n';

/** Routes of the recruitment area 'planning' (Dev1). Paths start with /recruitment/ and are linked from `menu.ts`. */
const plansRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/staffing-plans',
  beforeLoad: requirePermission(P.PLAN_VIEW),
  component: PlansPage,
});

const planDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/staffing-plans/$planId',
  beforeLoad: requirePermission(P.PLAN_VIEW),
  component: function PlanDetailRoute() {
    return <PlanDetailPage planId={planDetailRoute.useParams().planId} />;
  },
});

const requisitionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/requisitions',
  beforeLoad: requirePermission(P.REQUISITION_VIEW),
  component: RequisitionsPage,
});

const requisitionDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/requisitions/$requisitionId',
  beforeLoad: requirePermission(P.REQUISITION_VIEW),
  component: function RequisitionDetailRoute() {
    return <RequisitionDetailPage requisitionId={requisitionDetailRoute.useParams().requisitionId} />;
  },
});

const openingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/openings',
  beforeLoad: requirePermission(P.OPENING_VIEW),
  component: OpeningsPage,
});

const openingDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/openings/$openingId',
  beforeLoad: requirePermission(P.OPENING_VIEW),
  component: function OpeningDetailRoute() {
    return <OpeningDetailPage openingId={openingDetailRoute.useParams().openingId} />;
  },
});

const reportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/planning-reports',
  beforeLoad: requirePermission(P.PLANNING_REPORT_VIEW),
  component: PlanningReportsPage,
});

export const planningRoutes: AnyRoute[] = [
  plansRoute,
  planDetailRoute,
  requisitionsRoute,
  requisitionDetailRoute,
  openingsRoute,
  openingDetailRoute,
  reportsRoute,
];
