import { createRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { DevicesPage } from './DevicesPage';
import { EnrolmentMappingsPage } from './EnrolmentMappingsPage';
import { QuarantinePage } from './QuarantinePage';
import { PunchImportsPage } from './PunchImportsPage';
import { PunchLayoutsPage } from './PunchLayoutsPage';
import './i18n';

/** Punch sources (BRD 03 §4.3). Paths are linked from `menu.ts`. */
export const devicesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/devices',
  beforeLoad: requirePermission(P.DEVICE_VIEW),
  component: DevicesPage,
});

export const enrolmentMappingsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/enrolment-mappings',
  validateSearch: z.object({ deviceId: z.string().uuid().optional() }),
  beforeLoad: requirePermission(P.DEVICE_VIEW),
  component: function EnrolmentMappingsRoute() {
    const { deviceId } = enrolmentMappingsRoute.useSearch();
    return <EnrolmentMappingsPage key={deviceId ?? ''} initialDeviceId={deviceId} />;
  },
});

export const punchQuarantineRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/punches/quarantine',
  beforeLoad: requirePermission(P.PUNCH_VIEW),
  component: QuarantinePage,
});

/** Punch import batches and their void (US-ATT-020); `importJobId` comes from Core's import job page. */
export const punchImportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/punch-imports',
  validateSearch: z.object({ importJobId: z.string().uuid().optional() }),
  beforeLoad: requirePermission(P.PUNCH_VIEW),
  component: function PunchImportsRoute() {
    const { importJobId } = punchImportsRoute.useSearch();
    return <PunchImportsPage key={importJobId ?? ''} importJobId={importJobId} />;
  },
});

/** P2C US-ATT-017: tenant-defined punch file layouts (list needs `att.punch.import`; edit `att.device.update`). */
export const punchLayoutsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/punch-layouts',
  beforeLoad: requirePermission(P.PUNCH_IMPORT),
  component: PunchLayoutsPage,
});

export const devicesRoutes = [devicesRoute, enrolmentMappingsRoute, punchQuarantineRoute, punchImportsRoute, punchLayoutsRoute];
