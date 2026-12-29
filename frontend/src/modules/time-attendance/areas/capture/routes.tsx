import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { ConnectorsPage } from './ConnectorsPage';
import { GeofencesPage } from './GeofencesPage';
import { CheckInReviewPage } from './CheckInReviewPage';
import { MyCheckInPage } from './MyCheckInPage';
import './i18n';

/** Online time capture (Dev2 ta-p2, BR-ATT-021/023/024/026). Paths are linked from `menu.ts`. */
export const connectorsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/connectors',
  beforeLoad: requirePermission(P.DEVICE_VIEW),
  component: ConnectorsPage,
});

export const geofencesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/geofences',
  beforeLoad: requirePermission(P.GEOFENCE_VIEW),
  component: GeofencesPage,
});

export const checkInReviewRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/check-ins',
  beforeLoad: requirePermission(P.PUNCH_REVIEW),
  component: CheckInReviewPage,
});

/** ESS web check-in: the employee is always the caller (`att.punch.checkin`, SELF scope). */
export const myCheckInRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/me/check-in',
  beforeLoad: requirePermission(P.PUNCH_CHECKIN),
  component: MyCheckInPage,
});

export const captureRoutes = [connectorsRoute, geofencesRoute, checkInReviewRoute, myCheckInRoute];
