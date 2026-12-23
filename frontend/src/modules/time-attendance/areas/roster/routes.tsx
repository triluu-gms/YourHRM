import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { z } from 'zod';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { AttendancePermissions as P } from '../../permissions';
import { RostersPage } from './RostersPage';
import { ShiftSwapsPage } from './ShiftSwapsPage';
import { MyShiftSwapsPage } from './MyShiftSwapsPage';
import { DaySwapsPage } from './DaySwapsPage';
import './i18n';

/** Rosters, shift swaps and day swaps (Dev1 ta-p2, BR-ATT-004/017-019). Paths are linked from `menu.ts`. */
const rosterSearch = z.object({ rosterId: z.string().uuid().optional() });

/** `/attendance/rosters[?rosterId=…]`. */
export const rostersRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/rosters',
  validateSearch: rosterSearch,
  beforeLoad: requirePermission(P.ROSTER_VIEW),
  component: function RostersRoute() {
    const search = rostersRoute.useSearch();
    const navigate = rostersRoute.useNavigate();
    return <RostersPage rosterId={search.rosterId} onOpen={(rosterId) => void navigate({ search: { rosterId } })} />;
  },
});

export const shiftSwapsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/shift-swaps',
  beforeLoad: requirePermission(P.SHIFT_SWAP_VIEW),
  component: ShiftSwapsPage,
});

export const daySwapsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/day-swaps',
  beforeLoad: requirePermission(P.DAY_SWAP_VIEW),
  component: DaySwapsPage,
});

/** ESS: the caller's shift swaps (SELF scope, no ids in the path). */
export const myShiftSwapsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/attendance/me/shift-swaps',
  beforeLoad: requirePermission(P.SHIFT_SWAP_REQUEST),
  component: MyShiftSwapsPage,
});

export const rosterRoutes: AnyRoute[] = [rostersRoute, shiftSwapsRoute, daySwapsRoute, myShiftSwapsRoute];
