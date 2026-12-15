import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { integrationRouteList } from './routes';

/**
 * Integration slice (Phase 2): API clients (BR-SAAS-056), webhooks (058), integration hub (068), messaging channels
 * (066). Labels are `common:nav.saas.integration.*` (`modules/saas/i18n`).
 */
export const integrationMenu: MenuEntry[] = [
  {
    key: 'saas-integration',
    labelKey: 'nav.saas.integration.group',
    icon: 'thunderbolt',
    workspace: 'system',
    children: [
      { key: 'saas-api-clients', labelKey: 'nav.saas.integration.apiClients', path: '/saas/api-clients', permissions: [P.API_CLIENT_VIEW] },
      { key: 'saas-webhooks', labelKey: 'nav.saas.integration.webhooks', path: '/saas/webhooks', permissions: [P.WEBHOOK_VIEW] },
      { key: 'saas-integrations', labelKey: 'nav.saas.integration.integrations', path: '/saas/integrations', permissions: [P.INTEGRATION_VIEW] },
    ],
  },
];

export const integrationRoutes: AnyRoute[] = integrationRouteList;
