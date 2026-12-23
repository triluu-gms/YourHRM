import { createRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import { InboxPage } from './InboxPage';
import { DeliveriesPage } from './DeliveriesPage';
import { TemplatesPage } from './TemplatesPage';
import { TemplateOverridesPage } from './TemplateOverridesPage';
import { PreferencesPage } from './PreferencesPage';

/** Notification centre (BR-CORE-070). Paths are linked from `menu.ts` and the header bell; keep them. */
export const notificationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/notifications',
  // every signed-in user reads their own inbox
  component: InboxPage,
});
export const notificationDeliveriesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/notification-deliveries',
  beforeLoad: requirePermission(P.NOTIFICATION_ADMIN),
  component: DeliveriesPage,
});
export const notificationTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/notification-templates',
  beforeLoad: requirePermission(P.NOTIFICATION_TEMPLATE_VIEW),
  component: TemplatesPage,
});

// Dev3 core-p2: tenant overrides (BR-CORE-071) and the caller's own preferences (BR-CORE-072/073).
export const notificationTemplateOverridesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/notification-template-overrides',
  beforeLoad: requirePermission(P.NOTIFICATION_TEMPLATE_VIEW),
  component: TemplateOverridesPage,
});
export const notificationPreferencesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/core/me/notification-preferences',
  // every signed-in user manages their own preferences
  component: PreferencesPage,
});

export const notificationsRoutes = [
  notificationsRoute,
  notificationDeliveriesRoute,
  notificationTemplatesRoute,
  notificationTemplateOverridesRoute,
  notificationPreferencesRoute,
];
