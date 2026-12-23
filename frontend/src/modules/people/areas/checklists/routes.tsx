import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ChecklistDashboardPage } from './ChecklistDashboardPage';

/** Checklist dashboard (BR-PPL-060/062/063, Dev3 ppl-p2). */
export const checklistDashboardRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/checklists',
  beforeLoad: requirePermission(P.CHECKLIST_VIEW),
  component: ChecklistDashboardPage,
});

export const checklistsRoutes = [checklistDashboardRoute];
