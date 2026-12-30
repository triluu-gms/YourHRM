import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { SaasPermissions as P } from '../../permissions';
import { z } from 'zod';
import { ApiClientsPage } from './ApiClientsPage';
import { WebhooksPage } from './WebhooksPage';
import { IntegrationsPage } from './IntegrationsPage';
import { MessagingPage } from './MessagingPage';
import { MessagingPreferencesPage } from './MessagingPreferencesPage';
import './i18n';

/** Integration screens (Phase 2). Paths match `index.ts` (menu). */
export const apiClientsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/api-clients',
  beforeLoad: requirePermission(P.API_CLIENT_VIEW),
  component: ApiClientsPage,
});

export const webhooksRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/webhooks',
  validateSearch: z.object({ tab: z.enum(['subscriptions', 'deliveries', 'dead']).optional() }),
  beforeLoad: requirePermission(P.WEBHOOK_VIEW),
  component: function WebhooksRoute() {
    return <WebhooksPage initialTab={webhooksRoute.useSearch().tab} />;
  },
});

export const integrationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/integrations',
  beforeLoad: requirePermission(P.INTEGRATION_VIEW),
  component: IntegrationsPage,
});

export const messagingRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/messaging',
  beforeLoad: requirePermission(P.MESSAGING_CHANNEL_VIEW),
  component: MessagingPage,
});

export const messagingPreferencesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/saas/messaging/preferences',
  // every signed-in user chooses their own channels
  component: MessagingPreferencesPage,
});

export const integrationRouteList: AnyRoute[] = [apiClientsRoute, webhooksRoute, integrationsRoute, messagingRoute, messagingPreferencesRoute];
