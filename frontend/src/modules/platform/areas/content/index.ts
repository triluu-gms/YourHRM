import type { AnyRoute } from '@tanstack/react-router';
import type { PlatformMenuEntry } from '../../menu';
import { ContentRoles, routes } from './routes';

/**
 * Legal packs, statutory templates, master-data releases, support desk and grants, platform audit, security incidents, privacy registers.
 * This slice owns everything under `areas/content/`; routes hang under `platformRoute` (`../../shell`).
 * Labels are `nav.content.*` keys of the `platform` namespace.
 */
export const contentMenu: PlatformMenuEntry[] = [
  {
    key: 'content-legal',
    labelKey: 'nav.content.legal',
    icon: 'book',
    roles: [...ContentRoles.LEGAL],
    children: [
      { key: 'content-legal-packs', labelKey: 'nav.content.legalPacks', path: '/platform/legal-packs', roles: [...ContentRoles.LEGAL] },
      { key: 'content-templates', labelKey: 'nav.content.templates', path: '/platform/statutory-templates', roles: [...ContentRoles.LEGAL] },
    ],
  },
  { key: 'content-master-data', labelKey: 'nav.content.masterData', path: '/platform/master-data', icon: 'database', roles: [...ContentRoles.MASTER_DATA] },
  {
    key: 'content-support',
    labelKey: 'nav.content.support',
    icon: 'customer-service',
    roles: [...new Set([...ContentRoles.SUPPORT_GRANTS, ...ContentRoles.BREAK_GLASS, ...ContentRoles.DESK])],
    children: [
      { key: 'content-support-grants', labelKey: 'nav.content.supportGrants', path: '/platform/support/grants', roles: [...ContentRoles.SUPPORT_GRANTS] },
      { key: 'content-support-desk', labelKey: 'nav.content.supportDesk', path: '/platform/support/desk', roles: [...ContentRoles.DESK] },
      { key: 'content-break-glass-requests', labelKey: 'nav.content.breakGlassRequests', path: '/platform/support/break-glass/requests', roles: [...ContentRoles.BREAK_GLASS] },
      { key: 'content-break-glass', labelKey: 'nav.content.breakGlass', path: '/platform/support/break-glass', roles: [...ContentRoles.BREAK_GLASS] },
    ],
  },
  {
    key: 'content-security',
    labelKey: 'nav.content.security',
    icon: 'safety',
    roles: [...new Set([...ContentRoles.AUDIT, ...ContentRoles.INCIDENTS, ...ContentRoles.RETENTION])],
    children: [
      { key: 'content-audit', labelKey: 'nav.content.audit', path: '/platform/audit', roles: [...ContentRoles.AUDIT] },
      { key: 'content-incidents', labelKey: 'nav.content.incidents', path: '/platform/incidents', roles: [...ContentRoles.INCIDENTS] },
      { key: 'content-retention', labelKey: 'nav.content.retention', path: '/platform/retention', roles: [...ContentRoles.RETENTION] },
    ],
  },
];

export const contentRoutes: AnyRoute[] = routes;
