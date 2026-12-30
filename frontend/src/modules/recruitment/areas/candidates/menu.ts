import type { MenuEntry } from '@/shared/navigation';
import { RecruitmentPermissions as P } from '../../permissions';
import './i18n';

/** Menu entries of the recruitment area 'candidates' (Dev2); labels are `common:nav.rec.candidates.*` (./i18n). */
export const candidatesMenu: MenuEntry[] = [
  {
    key: 'rec-candidates',
    labelKey: 'nav.rec.candidates.group',
    icon: 'idcard',
    workspace: 'recruitment',
    children: [
      { key: 'rec-candidate-list', labelKey: 'nav.rec.candidates.candidates', path: '/recruitment/candidates', permissions: [P.CANDIDATE_VIEW] },
      { key: 'rec-applications', labelKey: 'nav.rec.candidates.applications', path: '/recruitment/applications', permissions: [P.APPLICATION_VIEW] },
      { key: 'rec-assigned-applications', labelKey: 'nav.rec.candidates.assigned', path: '/recruitment/assigned-applications', permissions: [P.APPLICATION_VIEW_ASSIGNED] },
      { key: 'rec-talent-pools', labelKey: 'nav.rec.candidates.talentPools', path: '/recruitment/talent-pools', permissions: [P.TALENT_POOL_VIEW] },
      { key: 'rec-pipeline-reports', labelKey: 'nav.rec.candidates.reports', path: '/recruitment/pipeline-reports', permissions: [P.PIPELINE_REPORT_VIEW] },
      { key: 'rec-pipeline-config', labelKey: 'nav.rec.candidates.pipelineConfig', path: '/recruitment/pipeline-config', permissions: [P.PIPELINE_CONFIG_VIEW] },
      { key: 'rec-message-templates', labelKey: 'nav.rec.candidates.messageTemplates', path: '/recruitment/message-templates', permissions: [P.CANDIDATE_MESSAGE_SEND] },
    ],
  },
];
