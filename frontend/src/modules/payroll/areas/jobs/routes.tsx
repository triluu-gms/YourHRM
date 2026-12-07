import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { PayrollPermissions as P } from '../../permissions';
import { JobReportsPage } from './JobReportsPage';
import { JobReportDetailPage } from './JobReportDetailPage';
import './i18n';

/** Payroll nightly job (BR-PAY-084, BR-PAY-123). Paths match `menu.ts` (`pay-job-reports`). */
export const jobReportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/jobs',
  beforeLoad: requirePermission(P.JOB_VIEW),
  component: JobReportsPage,
});

/** `/payroll/jobs/{id}`: the deep link of the `pay.PayrollJobIncidents` notification. */
export const jobReportDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/payroll/jobs/$reportId',
  beforeLoad: requirePermission(P.JOB_VIEW),
  component: function JobReportDetailRoute() {
    return <JobReportDetailPage reportId={jobReportDetailRoute.useParams().reportId} />;
  },
});

export const jobsRoutes: AnyRoute[] = [jobReportsRoute, jobReportDetailRoute];
