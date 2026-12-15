import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { LIFECYCLE_PATHS as PATH, lifecycleAreaRoutes } from './routes';

/**
 * Tenant data lifecycle, tenant side (Phase 2): offboarding and the full export (BR-SAAS-018), legal holds and the
 * retention job (BR-SAAS-082), sandboxes (BR-SAAS-031). This slice owns everything under `areas/lifecycle/`.
 */
export const lifecycleMenu: MenuEntry[] = [
  {
    key: 'saas-lifecycle',
    labelKey: 'nav.saas.lifecycle.group',
    icon: 'safety',
    workspace: 'system',
    children: [
      { key: 'saas-lifecycle-offboarding', labelKey: 'nav.saas.lifecycle.offboarding', path: PATH.offboarding, permissions: [P.OFFBOARDING_VIEW] },
      { key: 'saas-lifecycle-holds', labelKey: 'nav.saas.lifecycle.holds', path: PATH.holds, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-lifecycle-retention', labelKey: 'nav.saas.lifecycle.retentionRuns', path: PATH.retentionRuns, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-lifecycle-sandbox', labelKey: 'nav.saas.lifecycle.sandbox', path: PATH.sandbox, permissions: [P.SANDBOX_CREATE] },
    ],
  },
];

export const lifecycleRoutes: AnyRoute[] = lifecycleAreaRoutes;
