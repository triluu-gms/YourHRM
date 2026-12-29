import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { MssDashboardPage } from './MssDashboardPage';
import { MyTeamCalendarPage, TeamCalendarPage } from './TeamCalendarPage';
import { TripRequestsPage } from './TripRequestsPage';
import { SignoffPage } from './SignoffPage';
import { MyTimesheetConfirmationPage } from './MyTimesheetConfirmationPage';
import { PeriodConfirmationsPage } from './PeriodConfirmationsPage';
import './i18n';

const mssDashboardRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/mss',
  beforeLoad: requirePermission(P.MSS_VIEW),
  component: MssDashboardPage,
});

const teamCalendarRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/team-calendar',
  beforeLoad: requirePermission(P.TEAM_CALENDAR_VIEW),
  component: TeamCalendarPage,
});

const myTeamCalendarRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/me/team-calendar',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyTeamCalendarPage,
});

const tripRequestsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/trip-requests',
  beforeLoad: requirePermission(P.TRIP_VIEW),
  component: TripRequestsPage,
});

export const signoffRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/periods/$periodId/signoffs',
  beforeLoad: requirePermission(P.TIMESHEET_SIGNOFF),
  component: function SignoffRoute() {
    return <SignoffPage periodId={signoffRoute.useParams().periodId} />;
  },
});

// Dev4 ta-p2-r4 (D-ta-r3-dev4-02): HR's view of the answers of a period, closing comment-only disputes
export const periodConfirmationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/periods/$periodId/confirmations',
  beforeLoad: requirePermission(P.TIMESHEET_VIEW),
  component: function PeriodConfirmationsRoute() {
    return <PeriodConfirmationsPage periodId={periodConfirmationsRoute.useParams().periodId} />;
  },
});
// end Dev4 ta-p2-r4

const myConfirmationRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/me/timesheet-confirmation',
  beforeLoad: requirePermission(P.TIMESHEET_CONFIRM),
  component: MyTimesheetConfirmationPage,
});

/** Routes of the T&A `mss` area (Dev4 ta-p2: BR-ATT-069, 070, 077, 078, 081). */
export const mssRoutes: AnyRoute[] = [
  mssDashboardRoute,
  teamCalendarRoute,
  myTeamCalendarRoute,
  tripRequestsRoute,
  signoffRoute,
  myConfirmationRoute,
  periodConfirmationsRoute, // Dev4 ta-p2-r4
];
