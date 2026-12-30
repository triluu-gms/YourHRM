import type { AnyRoute } from '@tanstack/react-router';
import { PlatformRoles as R, type PlatformMenuEntry } from '../../menu';
import { consoleRouteList } from './routes';
import { ConsoleRoles } from './common';

/**
 * Console shell, operator login, tenants and commercial, platform operations (jobs, maintenance, quotas, toggles, notices, translations).
 * This slice owns everything under `areas/console/`; routes hang under `platformRoute` (`../../shell`).
 */
export const consoleMenu: PlatformMenuEntry[] = [
  { key: 'platform-home', labelKey: 'nav.home', path: '/platform', icon: 'dashboard' },
  {
    key: 'platform-tenants',
    labelKey: 'nav.console.tenants',
    icon: 'team',
    roles: [...ConsoleRoles.CATALOGUE],
    children: [
      { key: 'platform-tenant-catalogue', labelKey: 'nav.console.catalogue', path: '/platform/tenants', roles: [...ConsoleRoles.CATALOGUE] },
      { key: 'platform-tenant-provision', labelKey: 'nav.console.provision', path: '/platform/tenants/new', roles: [R.COMMERCIAL_ADMIN] },
    ],
  },
  {
    key: 'platform-ops',
    labelKey: 'nav.console.ops',
    icon: 'cloud',
    roles: [R.PLATFORM_OPS],
    children: [
      { key: 'platform-ops-jobs', labelKey: 'nav.console.jobs', path: '/platform/ops/jobs', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-maintenance', labelKey: 'nav.console.maintenance', path: '/platform/ops/maintenance', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-tenants', labelKey: 'nav.console.tenantOps', path: '/platform/ops/tenants', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-notices', labelKey: 'nav.console.notices', path: '/platform/ops/notices', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-translations', labelKey: 'nav.console.translations', path: '/platform/ops/translations', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-lifecycle', labelKey: 'nav.console.lifecycle', path: '/platform/ops/lifecycle', roles: [R.PLATFORM_OPS] },
      { key: 'platform-ops-tier-moves', labelKey: 'nav.console.tierMoves', path: '/platform/ops/tier-moves', roles: [R.PLATFORM_OPS] },
    ],
  },
];

export const consoleRoutes: AnyRoute[] = consoleRouteList;
