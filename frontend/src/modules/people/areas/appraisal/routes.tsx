import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { AppraisalCyclesPage } from './AppraisalCyclesPage';
import { MyAppraisalsPage } from './MyAppraisalsPage';
import './i18n';

export const appraisalCyclesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/appraisal-cycles',
  beforeLoad: requirePermission(P.APPRAISAL_VIEW),
  component: AppraisalCyclesPage,
});
export const myAppraisalsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/appraisals',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyAppraisalsPage,
});

export const appraisalRoutes = [appraisalCyclesRoute, myAppraisalsRoute];
