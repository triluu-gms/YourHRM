import { http, type ISODate, type ISOInstant, type Page, type UUID } from '@/shared/api';
import type { DocumentView, DownloadLink } from '../documents/api';

export type { DocumentView } from '../documents/api';

/** At most this many files per action (`WorkflowEngine.MAX_ATTACHMENTS`). */
export const MAX_ATTACHMENTS = 10;

/**
 * Types mirror `WorkflowController`, `WorkflowDefinitionController`, `WorkflowQueryService` and
 * `WorkflowDefinitionService` records 1:1 (field names exactly as serialised by Jackson).
 */

/** `vn.yourhrm.shared.workflow.api.WorkflowAction`. */
export type WorkflowAction =
  | 'APPROVE'
  | 'REJECT'
  | 'RETURN'
  | 'REQUEST_INFO'
  | 'PROVIDE_INFO'
  | 'WITHDRAW'
  | 'FORWARD'
  | 'COMMENT'
  | 'RESUBMIT'
  | 'BULK_APPROVE'
  /** FYI tasks (BR-CORE-053): the reader confirms; sent as APPROVE, logged as ACKNOWLEDGE. */
  | 'ACKNOWLEDGE';

/** Instance statuses written by `WorkflowEngine`. */
export type InstanceStatus =
  | 'IN_PROGRESS'
  | 'RETURNED'
  | 'INFO_REQUESTED'
  | 'APPROVED'
  | 'REJECTED'
  | 'WITHDRAWN'
  | 'CANCELLED'
  | string;

export type Summary = Record<string, unknown>;

/** `WorkflowQueryService.TaskItem`. */
export interface TaskItem {
  taskId: UUID;
  instanceId: UUID;
  processTypeCode: string;
  processNameVi: string;
  processNameEn?: string | null;
  stepNo: number;
  stepKey: string;
  stepNameVi?: string | null;
  requesterUserId: UUID;
  requesterName?: string | null;
  submittedAt: ISOInstant;
  assignedAt: ISOInstant;
  instanceStatus: InstanceStatus;
  summary: Summary;
  /** P2 (BR-CORE-053/055/057). */
  stepType?: StepType | string | null;
  branchKey?: string | null;
  dueAt?: ISOInstant | null;
  overdue?: boolean;
  /** Set when the caller holds the task as a delegate: whose task it is. */
  onBehalfOfName?: string | null;
  /** Set when the caller delegated this task away: who holds it now (the caller may still act). */
  delegatedToName?: string | null;
}

/** `WorkflowQueryService.RequestItem`. */
export interface RequestItem {
  instanceId: UUID;
  processTypeCode: string;
  processNameVi: string;
  processNameEn?: string | null;
  subjectType?: string | null;
  subjectId?: UUID | null;
  status: InstanceStatus;
  outcome?: string | null;
  currentStep?: number | null;
  submittedAt: ISOInstant;
  completedAt?: ISOInstant | null;
  summary: Summary;
}

/** `WorkflowQueryService.TaskView`. */
export interface TaskView {
  taskId: UUID;
  stepNo: number;
  stepKey: string;
  stepType?: string | null;
  assigneeUserId?: UUID | null;
  originalAssigneeUserId?: UUID | null;
  assignedVia?: string | null;
  status: string;
  outcome?: string | null;
  actedByUserId?: UUID | null;
  actedAt?: ISOInstant | null;
  comment?: string | null;
  branchKey?: string | null;
  branchStepNo?: number | null;
  dueAt?: ISOInstant | null;
  delegationId?: UUID | null;
  escalationLevel?: number | null;
}

/** `WorkflowQueryService.TrailEntry` (immutable approval history, BR-CORE-061). */
export interface TrailEntry {
  occurredAt: ISOInstant;
  action: string;
  actorType?: string | null;
  actorUserId?: UUID | null;
  actorName?: string | null;
  onBehalfOfUserId?: UUID | null;
  stepNo?: number | null;
  fromStatus?: string | null;
  toStatus?: string | null;
  comment?: string | null;
  attachmentIds: UUID[];
  channel?: string | null;
  clientIp?: string | null;
  userAgent?: string | null;
}

/** `ApproverChainResolver.ResolvedStep`. */
export interface ResolvedStep {
  stepNo: number;
  stepKey: string;
  nameVi: string;
  nameEn?: string | null;
  approvers: UUID[];
  via?: string | null;
  reason?: string | null;
  allowReturn: boolean;
  stepType?: StepType | string | null;
  branches?: ResolvedBranch[] | null;
  slaHours?: number | null;
  reminderHours?: number[] | null;
  onBreach?: BreachAction | string | null;
}

/** `ApproverChainResolver.ResolvedBranch`. */
export interface ResolvedBranch {
  branchKey: string;
  nameVi: string;
  nameEn?: string | null;
  steps: ResolvedStep[];
}

/** `WorkflowQueryService.InstanceDetail`. */
export interface InstanceDetail {
  instanceId: UUID;
  processTypeCode: string;
  ownerModule?: string | null;
  subjectType?: string | null;
  subjectId?: UUID | null;
  requesterUserId: UUID;
  onBehalfOfUserId?: UUID | null;
  legalEntityId?: UUID | null;
  orgUnitId?: UUID | null;
  status: InstanceStatus;
  outcome?: string | null;
  currentStep?: number | null;
  submittedAt: ISOInstant;
  completedAt?: ISOInstant | null;
  summary: Summary;
  approverChain: ResolvedStep[];
  tasks: TaskView[];
  trail: TrailEntry[];
  allowedActions: string[];
  myPendingTaskId?: UUID | null;
  /** Display name (or login) of every user id that appears in the detail. */
  userNames: Record<UUID, string>;
}

/** `WorkflowQueryService.ConsoleItem`. */
export interface ConsoleItem {
  instanceId: UUID;
  processTypeCode: string;
  status: InstanceStatus;
  submittedAt: ISOInstant;
  ageHours: number;
  requesterUserId: UUID;
  /** Display name (or login) of the requester; the console never shows the raw id. */
  requesterName?: string | null;
  callbackStatus?: string | null;
  lastError?: string | null;
}

/** `WorkflowQueryService.CallbackItem`. */
export interface CallbackItem {
  callbackId: UUID;
  instanceId: UUID;
  targetModule: string;
  outcome: string;
  status: string;
  attempts: number;
  lastError?: string | null;
  createdAt: ISOInstant;
}

/** `WorkflowEngine.BulkResult`. */
export interface BulkResult {
  taskId: UUID;
  approved: boolean;
  error?: string | null;
}

// ------------------------------------------------------------------------------------------ requests

/** `WorkflowController.TaskActionRequest`. */
export interface TaskActionRequest {
  action: WorkflowAction;
  comment?: string | null;
  attachmentIds?: UUID[] | null;
  forwardTo?: UUID | null;
  returnTo?: string | null;
}

/** `WorkflowController.InstanceActionRequest`. */
export interface InstanceActionRequest {
  action: WorkflowAction;
  comment?: string | null;
  attachmentIds?: UUID[] | null;
}

export interface BulkApproveRequest {
  taskIds: UUID[];
  comment?: string | null;
}

export interface ReassignRequest {
  toUserId: UUID;
  reason: string;
}

export interface ReassignAllRequest {
  fromUserId: UUID;
  toUserId: UUID;
  reason: string;
}

export interface CancelRequest {
  reason: string;
}

export interface ConsoleFilter {
  status?: string;
  processType?: string;
  olderThanHours?: number;
}

// ------------------------------------------------------------------------------------------ definitions

/** `ApproverResolver.Type`. */
export type ApproverResolverType =
  | 'LINE_MANAGER'
  | 'MANAGER_N_UP'
  | 'ORG_UNIT_MANAGER'
  | 'ROLE_IN_SCOPE'
  | 'USER'
  | 'REQUESTER_PICK'
  | 'REQUEST_FIELD'
  | 'POSITION_HOLDER'
  | 'FUNCTIONAL_MANAGER';

export interface ApproverResolver {
  type: ApproverResolverType;
  params: Record<string, string>;
}

/** `StepTemplate.StepType` (BR-CORE-053). */
export type StepType = 'SINGLE' | 'ANY_OF' | 'ALL_OF' | 'FYI' | 'PARALLEL';
export const STEP_TYPES: StepType[] = ['SINGLE', 'ANY_OF', 'ALL_OF', 'FYI', 'PARALLEL'];

/** `StepTemplate.BreachAction` (BR-CORE-057). */
export type BreachAction = 'NONE' | 'ESCALATE' | 'REASSIGN' | 'AUTO_APPROVE' | 'AUTO_REJECT';
export const BREACH_ACTIONS: BreachAction[] = ['NONE', 'ESCALATE', 'REASSIGN', 'AUTO_APPROVE', 'AUTO_REJECT'];

/** `StepCondition.Op`. */
export type ConditionOp = 'EQ' | 'NE' | 'IN' | 'NOT_IN' | 'GT' | 'GTE' | 'LT' | 'LTE' | 'EMPTY' | 'NOT_EMPTY';
export const CONDITION_OPS: ConditionOp[] = ['EQ', 'NE', 'IN', 'NOT_IN', 'GT', 'GTE', 'LT', 'LTE', 'EMPTY', 'NOT_EMPTY'];

/** `vn.yourhrm.shared.workflow.api.StepCondition`: the step is skipped when every condition holds. */
export interface StepCondition {
  field: string;
  op: ConditionOp;
  values: string[];
}

/** `StepTemplate.Branch`: a parallel branch, an ordered list of non-parallel steps. */
export interface StepBranch {
  branchKey: string;
  nameVi: string;
  nameEn?: string | null;
  steps: StepTemplate[];
}

/** `vn.yourhrm.shared.workflow.api.StepTemplate` (P1 fields + the P2 step model). */
export interface StepTemplate {
  stepKey: string;
  nameVi: string;
  nameEn?: string | null;
  /** Null only for PARALLEL. */
  resolver: ApproverResolver | null;
  allowReturn: boolean;
  stepType?: StepType | null;
  extraResolvers?: ApproverResolver[] | null;
  skipIf?: StepCondition[] | null;
  branches?: StepBranch[] | null;
  slaHours?: number | null;
  reminderHours?: number[] | null;
  onBreach?: BreachAction | null;
  /**
   * CORE-P2-31: permission code this step's approval exercises (SoD SAME_ACTOR), overriding the process type's
   * `approvalPermission`; null/absent = the process type's.
   */
  permission?: string | null;
}

/** `WorkflowDefinitionService.Conditions`; empty sets match anything. */
export interface Conditions {
  legalEntityIds: UUID[];
  orgUnitIds: UUID[];
  locationIds: UUID[];
  employeeCategoryIds: UUID[];
  gradeIds?: UUID[];
  fields: Record<string, string[]>;
}

export type ResolverFailurePolicy = 'SKIP' | 'ESCALATE_UP' | 'LE_HR_ADMIN' | 'FAIL';

/** `WorkflowDefinitionService.VersionView`. */
export interface VersionView {
  id: UUID;
  versionNo: number;
  status: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  conditions: Conditions;
  steps: StepTemplate[];
  onResolverFailure: ResolverFailurePolicy | string;
  reresolveOnOrgChange?: boolean;
  publishedAt?: ISOInstant | null;
}

/** `WorkflowDefinitionService.DefinitionView`. */
export interface DefinitionView {
  id: UUID;
  processTypeCode: string;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  matchPriority: number;
  status: string;
  versions: VersionView[];
}

/** `WorkflowDefinitionService.ProcessTypeView`. */
export interface ProcessTypeView {
  code: string;
  ownerModule: string;
  nameVi: string;
  nameEn?: string | null;
  conditionFields: string[];
  allowedActions: string[];
  allowsAutoApprove: boolean;
  requiresStepUp: boolean;
  active: boolean;
  hasVendorDefault: boolean;
  /** CORE-P2-01/02: a requester who is an approver of a step approves it at once (SELF_APPROVE). */
  allowsSelfApproval?: boolean;
  /** CORE-P2-16: permission code exercised by the approval steps (SoD SAME_ACTOR); null = no check. */
  approvalPermission?: string | null;
}

/** `WorkflowDefinitionController.PublishDefinitionRequest`. */
export interface PublishDefinitionRequest {
  processTypeCode: string;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  matchPriority?: number | null;
  conditions?: Partial<Conditions> | null;
  steps: StepTemplate[];
  onResolverFailure?: ResolverFailurePolicy | null;
  validFrom: ISODate;
}

/** `WorkflowDefinitionController.DraftRequest` (designer, BR-CORE-051): a publish without a date. */
export interface DraftRequest {
  processTypeCode: string;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  matchPriority?: number | null;
  conditions?: Partial<Conditions> | null;
  steps: StepTemplate[];
  onResolverFailure?: ResolverFailurePolicy | null;
  reresolveOnOrgChange?: boolean;
}

/** `WorkflowDefinitionController.PreviewRequestBody`. */
export interface PreviewRequest {
  processTypeCode: string;
  steps: StepTemplate[];
  onResolverFailure?: ResolverFailurePolicy | null;
  requesterUserId?: UUID | null;
  legalEntityId?: UUID | null;
  orgUnitId?: UUID | null;
  locationId?: UUID | null;
  employeeCategoryId?: UUID | null;
  conditionValues?: Record<string, unknown>;
}

/** `WorkflowDefinitionService.PreviewResult`: `error` is the resolver's refusal (e.g. FAIL policy). */
export interface PreviewResult {
  chain: ResolvedStep[];
  userNames: Record<UUID, string>;
  error?: string | null;
}

// ------------------------------------------------------------------------------------------ delegation (BR-CORE-055)

/** `DelegationService.DelegationView`; `validTo` is exclusive. */
export interface DelegationView {
  id: UUID;
  delegatorUserId: UUID;
  delegatorName?: string | null;
  delegateUserId: UUID;
  delegateName?: string | null;
  /** Null = every process type. */
  processTypeCodes?: string[] | null;
  includePending: boolean;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reason?: string | null;
  source: 'SELF' | 'ADMIN' | string;
  status: 'ACTIVE' | 'REVOKED' | 'EXPIRED' | string;
  createdAt: ISOInstant;
  pendingAppliedAt?: ISOInstant | null;
  /** Active and covering today. */
  current: boolean;
}

/** `DelegationController.CreateRequest`. */
export interface CreateDelegationRequest {
  delegateUserId: UUID;
  processTypeCodes?: string[] | null;
  includePending: boolean;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reason?: string | null;
}

/** `DelegationController.AdminCreateRequest` (`core.workflow.reassign`, tenant-wide). */
export interface AdminCreateDelegationRequest extends CreateDelegationRequest {
  delegatorUserId: UUID;
}

// ------------------------------------------------------------------------------------------ SLA, re-resolution, channels

/** `WorkflowSlaReport.Row` (BR-CORE-057). */
export interface SlaReportRow {
  processTypeCode: string;
  processNameVi: string;
  processNameEn?: string | null;
  stepKey: string;
  tasks: number;
  decided: number;
  decidedOnTime: number;
  breached: number;
  openOverdue: number;
  avgHoursToDecide?: number | null;
  /** 0..1, null when nothing was decided. */
  onTimeRate?: number | null;
}

/** `WorkflowReresolutionService.Outcome` (BR-CORE-058). */
export interface ReresolveOutcome {
  instanceId: UUID;
  result: 'CHANGED' | 'UNCHANGED' | 'FAILED' | string;
  detail?: string | null;
}

/** Approval channels of the tenant (BR-CORE-059). */
export type ApprovalChannel = 'WEB' | 'EMAIL_LINK' | 'ZALO_LINK' | 'MOBILE' | string;

/** Minimal projection of `UserService.UserView` for the user pickers (reassign, forward). */
export interface UserRef {
  id: UUID;
  login: string;
  displayName?: string | null;
  email?: string | null;
  status: string;
}

// ------------------------------------------------------------------------------------------ client

const WF = '/core/workflow';

export const workflowApi = {
  tasks: (processType?: string) => http.get<TaskItem[]>(`${WF}/tasks`, { params: { processType } }),
  taskCounts: () => http.get<Record<string, number>>(`${WF}/tasks/counts`),
  act: (taskId: UUID, body: TaskActionRequest) => http.post<void>(`${WF}/tasks/${taskId}/actions`, body),
  bulkApprove: (body: BulkApproveRequest) => http.post<BulkResult[]>(`${WF}/tasks/bulk-approve`, body),
  reassignTask: (taskId: UUID, body: ReassignRequest) => http.post<void>(`${WF}/tasks/${taskId}/reassign`, body),
  reassignAll: (body: ReassignAllRequest) => http.post<UUID[]>(`${WF}/reassignments`, body),

  requests: (status?: string) => http.get<RequestItem[]>(`${WF}/requests`, { params: { status } }),
  instance: (instanceId: UUID) => http.get<InstanceDetail>(`${WF}/instances/${instanceId}`),
  trail: (instanceId: UUID) => http.get<TrailEntry[]>(`${WF}/instances/${instanceId}/trail`),
  instanceAction: (instanceId: UUID, body: InstanceActionRequest) =>
    http.post<void>(`${WF}/instances/${instanceId}/actions`, body),
  cancel: (instanceId: UUID, body: CancelRequest) => http.post<void>(`${WF}/instances/${instanceId}/cancel`, body),

  /** Files of the request (BR-CORE-054), stored by the document service as `WORKFLOW_ATTACHMENT`. */
  attachments: (instanceId: UUID) => http.get<DocumentView[]>(`${WF}/instances/${instanceId}/attachments`),
  /** Only the requester and the approvers; the tenant's size / type limits apply, the file is then virus-scanned. */
  uploadAttachment: (instanceId: UUID, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return http.post<DocumentView>(`${WF}/instances/${instanceId}/attachments`, form);
  },
  attachmentLink: (instanceId: UUID, documentId: UUID) =>
    http.post<DownloadLink>(`${WF}/instances/${instanceId}/attachments/${documentId}/download-link`),
  /** The printable approval trail, PDF/A (BR-CORE-061). */
  trailPdf: (instanceId: UUID) => http.download(`${WF}/instances/${instanceId}/trail/pdf`),

  consoleInstances: (filter: ConsoleFilter) => http.get<ConsoleItem[]>(`${WF}/console/instances`, { params: { ...filter } }),
  consoleCallbacks: () => http.get<CallbackItem[]>(`${WF}/console/callbacks`),
  retryCallback: (callbackId: UUID) => http.post<void>(`${WF}/console/callbacks/${callbackId}/retry`),

  processTypes: () => http.get<ProcessTypeView[]>('/core/process-types'),
  definitions: (processType?: string) => http.get<DefinitionView[]>('/core/workflow-definitions', { params: { processType } }),
  definition: (definitionId: UUID) => http.get<DefinitionView>(`/core/workflow-definitions/${definitionId}`),
  publishDefinition: (body: PublishDefinitionRequest) => http.post<DefinitionView>('/core/workflow-definitions', body),
  saveDraft: (body: DraftRequest) => http.post<DefinitionView>('/core/workflow-definitions/drafts', body),
  publishDraft: (definitionId: UUID, versionId: UUID, validFrom: ISODate) =>
    http.post<DefinitionView>(`/core/workflow-definitions/${definitionId}/versions/${versionId}/publish`, { validFrom }),
  deleteDraft: (definitionId: UUID, versionId: UUID) =>
    http.delete<DefinitionView>(`/core/workflow-definitions/${definitionId}/versions/${versionId}`),
  setDefinitionStatus: (definitionId: UUID, status: 'ACTIVE' | 'INACTIVE') =>
    http.put<DefinitionView>(`/core/workflow-definitions/${definitionId}/status`, { status }),
  preview: (body: PreviewRequest) => http.post<PreviewResult>('/core/workflow-definitions/preview', body),

  myDelegations: () => http.get<DelegationView[]>(`${WF}/delegations/mine`),
  createDelegation: (body: CreateDelegationRequest) => http.post<DelegationView>(`${WF}/delegations`, body),
  revokeDelegation: (id: UUID) => http.post<DelegationView>(`${WF}/delegations/${id}/revoke`),
  allDelegations: (status?: string) => http.get<DelegationView[]>(`${WF}/delegations`, { params: { status } }),
  createDelegationFor: (body: AdminCreateDelegationRequest) => http.post<DelegationView>(`${WF}/delegations/admin`, body),
  adminRevokeDelegation: (id: UUID) => http.post<DelegationView>(`${WF}/delegations/${id}/admin-revoke`),

  reresolve: (instanceId: UUID, reason: string) =>
    http.post<ReresolveOutcome>(`${WF}/instances/${instanceId}/reresolve`, { reason }),
  slaReport: (from: ISODate, to: ISODate, processType?: string) =>
    http.get<SlaReportRow[]>(`${WF}/console/sla`, { params: { from, to, processType } }),
  channels: () => http.get<ApprovalChannel[]>(`${WF}/channels`),

  /** `GET /core/users?q=` (UserController.search) — only the fields the pickers need. */
  searchUsers: (q: string) => http.get<Page<UserRef>>('/core/users', { params: { q, status: 'ACTIVE', page: 0, size: 20 } }),
};
