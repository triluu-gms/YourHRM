import type { AnyRoute } from '@tanstack/react-router';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { PRIVACY_PATHS as PATH, privacyAreaRoutes } from './routes';

/**
 * DPO and tenant security administration (EP-SAAS-03 tenant side, EP-SAAS-04 admin, EP-SAAS-06).
 * This slice owns everything under `areas/privacy/`; it exports its menu entries and routes here. All three groups
 * live in the `system` workspace, next to Core's access administration.
 */
export const privacyMenu: MenuEntry[] = [
  {
    key: 'saas-privacy',
    labelKey: 'nav.saas.privacy.group',
    icon: 'lock',
    workspace: 'system',
    children: [
      { key: 'saas-privacy-dsr', labelKey: 'nav.saas.privacy.dsr', path: PATH.dsr, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-privacy-inventory', labelKey: 'nav.saas.privacy.inventory', path: PATH.inventory, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-privacy-retention', labelKey: 'nav.saas.privacy.retention', path: PATH.retention, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-privacy-consents', labelKey: 'nav.saas.privacy.consents', path: PATH.consents, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-privacy-dpia', labelKey: 'nav.saas.privacy.dpia', path: PATH.dpia, permissions: [P.PRIVACY_VIEW] },
      { key: 'saas-privacy-incidents', labelKey: 'nav.saas.privacy.incidents', path: PATH.incidents, permissions: [P.PRIVACY_VIEW] },
    ],
  },
  {
    key: 'saas-security',
    labelKey: 'nav.saas.privacy.securityGroup',
    icon: 'safety',
    workspace: 'system',
    children: [
      { key: 'saas-security-policy', labelKey: 'nav.saas.privacy.policy', path: PATH.policy, permissions: [P.IDENTITY_POLICY_VIEW] },
      { key: 'saas-security-sso', labelKey: 'nav.saas.privacy.sso', path: PATH.sso, permissions: [P.IDENTITY_POLICY_VIEW] },
      { key: 'saas-security-users', labelKey: 'nav.saas.privacy.users', path: PATH.users, permissions: [P.USER_SESSION_REVOKE, P.USER_MFA_RESET] },
      { key: 'saas-security-ess', labelKey: 'nav.saas.privacy.essActivation', path: PATH.essActivation, permissions: [P.ESS_ACTIVATION_VIEW] },
      { key: 'saas-security-report', labelKey: 'nav.saas.privacy.report', path: PATH.report, permissions: [P.SECURITY_REPORT_VIEW] },
    ],
  },
  {
    key: 'saas-support',
    labelKey: 'nav.saas.privacy.supportGroup',
    icon: 'audit',
    workspace: 'system',
    children: [
      { key: 'saas-support-grants', labelKey: 'nav.saas.privacy.grants', path: PATH.grants, permissions: [P.SUPPORT_GRANT_VIEW] },
      { key: 'saas-support-log', labelKey: 'nav.saas.privacy.accessLog', path: PATH.accessLog, permissions: [P.OPERATOR_ACCESS_LOG_VIEW] },
    ],
  },
];

export const privacyRoutes: AnyRoute[] = privacyAreaRoutes;
