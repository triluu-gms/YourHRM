import type { AnyRoute } from '@tanstack/react-router';
import type { ComponentType } from 'react';
import type { MenuEntry } from '@/shared/navigation';
import { SaasPermissions as P } from '../../permissions';
import { goliveRouteList } from './routes';
import { NoticeHeaderWidget } from './NoticesPage';

/**
 * Go-live onboarding dashboard (EP-SAAS-09) and tenant operations (settings, jobs, tickets, notices: EP-SAAS-01/10).
 * This slice owns everything under `areas/golive/`; it exports its menu entries and routes here.
 * Labels are `common:nav.saas.golive.*` (`modules/saas/i18n`).
 */
export const goliveMenu: MenuEntry[] = [
  {
    key: 'saas-golive',
    labelKey: 'nav.saas.golive.group',
    icon: 'check',
    workspace: 'organization',
    children: [
      { key: 'saas-onboarding', labelKey: 'nav.saas.golive.onboarding', path: '/saas/onboarding', permissions: [P.GOLIVE_VIEW] },
      { key: 'saas-golive-plans', labelKey: 'nav.saas.golive.plans', path: '/saas/go-live', permissions: [P.GOLIVE_VIEW] },
    ],
  },
  {
    key: 'saas-ops',
    labelKey: 'nav.saas.golive.ops',
    icon: 'setting',
    workspace: 'system',
    children: [
      { key: 'saas-tenant-settings', labelKey: 'nav.saas.golive.settings', path: '/saas/tenant-settings', permissions: [P.TENANT_SETTINGS_UPDATE] },
      { key: 'saas-mail-settings', labelKey: 'nav.saas.golive.mail', path: '/saas/mail-settings', permissions: [P.MAIL_SETTINGS_VIEW] },
      { key: 'saas-jobs', labelKey: 'nav.saas.golive.jobs', path: '/saas/jobs', permissions: [P.JOB_VIEW] },
      { key: 'saas-support-tickets', labelKey: 'nav.saas.golive.tickets', path: '/saas/support-tickets', permissions: [P.SUPPORT_TICKET_VIEW] },
      { key: 'saas-notices', labelKey: 'nav.saas.golive.notices', path: '/saas/notices', permissions: [P.RELEASE_NOTICE_VIEW] },
      {
        key: 'saas-feature-toggles',
        labelKey: 'nav.saas.golive.toggles',
        path: '/saas/feature-toggles',
        permissions: [P.FEATURE_TOGGLE_UPDATE, P.RELEASE_NOTICE_VIEW],
      },
      { key: 'saas-legal-provenance', labelKey: 'nav.saas.golive.provenance', path: '/saas/legal-provenance', permissions: [P.LEGAL_PARAM_VIEW] },
    ],
  },
];

export const goliveRoutes: AnyRoute[] = goliveRouteList;

/**
 * Header widget: the release / maintenance notice bell (US-SAAS-073). `modules/saas/index.ts` does not wire header
 * widgets yet; the lead adds `headerWidgets: [...goliveHeaderWidgets]` to `saasRegistry` when merging.
 */
export const goliveHeaderWidgets: ComponentType[] = [NoticeHeaderWidget];
