import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { routes } from './routes';

/**
 * Report catalogue, list export, statutory templates and the output file centre (EP-SAAS-07).
 * This slice owns everything under `areas/files/`; it exports its menu entries and routes here.
 * The generic list-export control lives in `@/shared/components` (`ListExportButton`).
 */
export const filesMenu: MenuEntry[] = [
  {
    key: 'saas-files',
    labelKey: 'nav.saas.files.group',
    icon: 'file',
    workspace: 'system',
    children: [
      { key: 'saas-reports', labelKey: 'nav.saas.files.reports', path: '/saas/reports', permissions: [P.REPORT_VIEW] },
      { key: 'saas-report-exports', labelKey: 'nav.saas.files.myExports', path: '/saas/report-exports', permissions: [P.REPORT_EXPORT] },
      { key: 'saas-report-schedules', labelKey: 'nav.saas.files.schedules', path: '/saas/report-schedules', permissions: [P.REPORT_SCHEDULE_UPDATE] },
      { key: 'saas-output-files', labelKey: 'nav.saas.files.outputFiles', path: '/saas/output-files', permissions: [P.OUTPUT_FILE_VIEW] },
      {
        key: 'saas-statutory-templates',
        labelKey: 'nav.saas.files.statutoryTemplates',
        path: '/saas/statutory-templates',
        permissions: [P.STATUTORY_TEMPLATE_VIEW],
      },
    ],
  },
];

export const filesRoutes: AnyRoute[] = routes;
