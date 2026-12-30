import { createRoute, type AnyRoute } from '@tanstack/react-router';
import { adminRoute } from '@/shared/routing';
import { requirePermission } from '@/shared/auth';
import { RecruitmentPermissions as P } from '../../permissions';
import { CandidatesPage } from './CandidatesPage';
import { CandidateDetailPage } from './CandidateDetailPage';
import { ApplicationsPage } from './ApplicationsPage';
import { PipelineBoardPage } from './PipelineBoardPage';
import { PipelineConfigPage } from './PipelineConfigPage';
import { MessageTemplatesPage } from './MessageTemplatesPage';
import { TalentPoolsPage } from './TalentPoolsPage';
import { PipelineReportsPage } from './PipelineReportsPage';
import { AssignedApplicationsPage } from './AssignedApplicationsPage';
import './i18n';

export const candidatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/candidates',
  beforeLoad: requirePermission(P.CANDIDATE_VIEW),
  component: CandidatesPage,
});

export const candidateDetailRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/candidates/$candidateId',
  beforeLoad: requirePermission(P.CANDIDATE_VIEW),
  component: function CandidateDetailRoute() {
    return <CandidateDetailPage candidateId={candidateDetailRoute.useParams().candidateId} />;
  },
});

export const applicationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/applications',
  beforeLoad: requirePermission(P.APPLICATION_VIEW),
  component: ApplicationsPage,
});

/** The opening's pipeline board; Dev1's opening pages link here. */
export const pipelineBoardRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/openings/$openingId/board',
  beforeLoad: requirePermission(P.APPLICATION_VIEW),
  component: function PipelineBoardRoute() {
    return <PipelineBoardPage openingId={pipelineBoardRoute.useParams().openingId} />;
  },
});

export const pipelineConfigRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/pipeline-config',
  beforeLoad: requirePermission(P.PIPELINE_CONFIG_VIEW),
  component: PipelineConfigPage,
});

export const messageTemplatesRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/message-templates',
  beforeLoad: requirePermission(P.CANDIDATE_MESSAGE_SEND),
  component: MessageTemplatesPage,
});

export const talentPoolsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/talent-pools',
  beforeLoad: requirePermission(P.TALENT_POOL_VIEW),
  component: TalentPoolsPage,
});

export const pipelineReportsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/pipeline-reports',
  beforeLoad: requirePermission(P.PIPELINE_REPORT_VIEW),
  component: PipelineReportsPage,
});

/** Hiring managers / interviewers: their assigned applications only (BR-REC-032). */
export const assignedApplicationsRoute = createRoute({
  getParentRoute: () => adminRoute,
  path: '/recruitment/assigned-applications',
  beforeLoad: requirePermission(P.APPLICATION_VIEW_ASSIGNED),
  component: AssignedApplicationsPage,
});

/** Routes of the recruitment area 'candidates' (Dev2, BR-REC-020..032, R-03/R-04/R-09). Paths start with /recruitment/. */
export const candidatesRoutes: AnyRoute[] = [
  candidatesRoute,
  candidateDetailRoute,
  applicationsRoute,
  pipelineBoardRoute,
  pipelineConfigRoute,
  messageTemplatesRoute,
  talentPoolsRoute,
  pipelineReportsRoute,
  assignedApplicationsRoute,
];
