import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { TrainingSessionsPage } from './TrainingSessionsPage';
import { TrainingSessionDetailPage } from './TrainingSessionDetailPage';
import { TrainingCoursesPage } from './TrainingCoursesPage';
import { TrainingBondsPage } from './TrainingBondsPage';
import { TrainingCompliancePage } from './TrainingCompliancePage';
import { MyTrainingPage } from './MyTrainingPage';
import './i18n';

export const trainingSessionsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-sessions',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: TrainingSessionsPage,
});
export const trainingSessionDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-sessions/$sessionId',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: function TrainingSessionDetailRoute() {
    return <TrainingSessionDetailPage sessionId={trainingSessionDetailRoute.useParams().sessionId} />;
  },
});
export const trainingCoursesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-courses',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: TrainingCoursesPage,
});
export const trainingBondsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/people/training-bonds',
  beforeLoad: requirePermission(P.TRAINING_VIEW),
  component: TrainingBondsPage,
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

export const trainingRoutes = [
  trainingSessionsRoute,
  trainingSessionDetailRoute,
  trainingCoursesRoute,
  trainingBondsRoute,
  trainingComplianceRoute,
  myTrainingRoute,
];
