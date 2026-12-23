import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { PeopleEventsPage } from './PeopleEventsPage';
import './i18n';

/** People events applied to payroll (BR-PAY-086 P2, BR-PAY-094). Path matches `menu.ts`. */
export const peopleEventsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/people-events',
  beforeLoad: requirePermission(P.PEOPLE_EVENT_VIEW),
  component: PeopleEventsPage,
});

export const peopleEventsRoutes: AnyRoute[] = [peopleEventsRoute];
