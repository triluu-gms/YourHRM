import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { ReportCataloguePage } from './ReportCataloguePage';
import { ReportPage } from './ReportPage';
import { StatutoryTemplatesPage } from './StatutoryTemplatesPage';
import { OutputFilesPage } from './OutputFilesPage';
import { BackgroundExportsPage } from './BackgroundExportsPage';
import { ReportSchedulesPage } from './ReportSchedulesPage';
import './i18n';

/** EP-SAAS-07 screens. Paths match the menu in `index.ts`. */
export const reportCatalogueRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/reports',
  beforeLoad: requirePermission(P.REPORT_VIEW),
  component: ReportCataloguePage,
});

export const reportRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/reports/$code',
  beforeLoad: requirePermission(P.REPORT_VIEW),
  component: function ReportRoute() {
    const { code } = reportRoute.useParams();
    return <ReportPage key={code} code={code} />;
  },
});

export const statutoryTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/statutory-templates',
  beforeLoad: requirePermission(P.STATUTORY_TEMPLATE_VIEW),
  component: StatutoryTemplatesPage,
});

export const outputFilesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/output-files',
  beforeLoad: requirePermission(P.OUTPUT_FILE_VIEW),
  component: OutputFilesPage,
});

/** "My exports" (BR-SAAS-053); the "report ready" notification links here. */
export const backgroundExportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/report-exports',
  beforeLoad: requirePermission(P.REPORT_EXPORT),
  component: BackgroundExportsPage,
});

/** Scheduled reports (BR-SAAS-048). */
export const reportSchedulesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/report-schedules',
  beforeLoad: requirePermission(P.REPORT_SCHEDULE_UPDATE),
  component: ReportSchedulesPage,
});

export const routes: AnyRoute[] = [
  reportCatalogueRoute,
  reportRoute,
  statutoryTemplatesRoute,
  outputFilesRoute,
  backgroundExportsRoute,
  reportSchedulesRoute,
];
