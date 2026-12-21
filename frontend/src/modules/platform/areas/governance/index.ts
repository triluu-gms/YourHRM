import type { AnyRoute } from '@tanstack/react-router';
import type { PlatformMenuEntry } from '../../menu';
import { GovernanceRoles, governanceRouteList } from './routes';

/**
 * SaaS Phase 2 governance in the operator console: feature flags and kill-switches (BR-SAAS-009), break-glass
 * (BR-SAAS-036), impersonation (BR-SAAS-035), tenant SSO (BR-SAAS-040/041) and custom domains (BR-SAAS-030).
 * This slice owns everything under `areas/governance/`; labels are `nav.governance.*` (merged by `./i18n`).
 */
export const governanceMenu: PlatformMenuEntry[] = [
  {
    key: 'gov',
    labelKey: 'nav.governance.group',
    icon: 'safety',
    roles: [...new Set([...GovernanceRoles.FLAGS])],
    children: [{ key: 'gov-flags', labelKey: 'nav.governance.flags', path: '/platform/ops/flags', roles: [...GovernanceRoles.FLAGS] }],
  },
];

export const governanceRoutes: AnyRoute[] = governanceRouteList;
