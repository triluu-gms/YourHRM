import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { TrainingSessionsPage } from './TrainingSessionsPage';
import { TrainingCompliancePage } from './TrainingCompliancePage';
import { MyTrainingPage } from './MyTrainingPage';
import './i18n';

export const trainingSessionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-sessions',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: TrainingSessionsPage,
});
export const trainingComplianceRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-compliance',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: TrainingCompliancePage,
});
export const myTrainingRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/me/training',
  beforeLoad: requirePermission(P.ESS_VIEW),
  component: MyTrainingPage,
});

export const trainingRoutes = [trainingSessionsRoute, trainingComplianceRoute, myTrainingRoute];
