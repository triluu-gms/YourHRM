import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { essAdminRoutes, essPublicRouteList } from './routes';
import { ESS_PATHS } from './paths';

/**
 * Employee self-service: account and security, consent, data-subject requests, leaver access (EP-SAAS-04/06/08).
 * This slice owns everything under `areas/ess/`; it exports its menu entries and routes here.
 * The former-employee landing page has no menu entry: the e-mail code sign-in leads there.
 */
export const essMenu: MenuEntry[] = [
  {
    key: 'saas-ess',
    labelKey: 'nav.saas.ess.group',
    icon: 'lock',
    workspace: 'me',
    children: [
      { key: 'saas-me-account', labelKey: 'nav.saas.ess.account', path: ESS_PATHS.account },
      { key: 'saas-me-privacy', labelKey: 'nav.saas.ess.privacy', path: ESS_PATHS.privacy, permissions: [P.PRIVACY_SELF] },
    ],
  },
];

/** Routes under the authenticated shell (`adminRoute`). */
export const essRoutes: AnyRoute[] = essAdminRoutes;

/** Public routes (no session): the former-employee code sign-in. Wired next to `/login` by `app/router.tsx`. */
export const essPublicRoutes: AnyRoute[] = essPublicRouteList;
