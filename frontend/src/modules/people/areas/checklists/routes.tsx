import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { ChecklistDashboardPage } from './ChecklistDashboardPage';
import { ChecklistTemplateEditorPage, ChecklistTemplatesPage } from './ChecklistTemplatesPage';

/** Checklist dashboard (BR-PPL-060/062/063, Dev3 ppl-p2). */
export const checklistDashboardRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/checklists',
  beforeLoad: requirePermission(P.CHECKLIST_VIEW),
  component: ChecklistDashboardPage,
});

/** Checklist templates (BR-PPL-060). */
export const checklistTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/checklist-templates',
  beforeLoad: requirePermission(P.CHECKLIST_TEMPLATE_VIEW),
  component: ChecklistTemplatesPage,
});

/** One template; `new` creates one. */
export const checklistTemplateRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/checklist-templates/$templateId',
  beforeLoad: requirePermission(P.CHECKLIST_TEMPLATE_VIEW),
  component: function ChecklistTemplateRoute() {
    const { templateId } = checklistTemplateRoute.useParams();
    return <ChecklistTemplateEditorPage key={templateId} templateId={templateId} />;
  },
});

export const checklistsRoutes = [checklistDashboardRoute, checklistTemplatesRoute, checklistTemplateRoute];
