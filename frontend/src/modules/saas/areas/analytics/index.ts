import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { analyticsRouteList } from './routes';

/**
 * Analytics slice (Phase 2): report designer (BR-SAAS-049), role dashboards (050), HR analytics (051).
 * Label is `common:nav.saas.analytics` (`modules/saas/i18n`).
 */
export const analyticsMenu: MenuEntry[] = [
  {
    key: 'saas-analytics',
    labelKey: 'nav.saas.analytics',
    icon: 'chart',
    workspace: 'system',
    path: '/saas/analytics',
    permissions: [P.DASHBOARD_VIEW, P.REPORT_DESIGN_CREATE, P.ANALYTICS_VIEW],
  },
];

export const analyticsRoutes: AnyRoute[] = analyticsRouteList;
