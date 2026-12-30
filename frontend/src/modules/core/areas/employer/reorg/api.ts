import { http, type ISODate, type UUID } from '@/shared/api';

/*
 * Restructuring packages (BR-CORE-013..015) and the org chart (BR-CORE-016). Types mirror `ReorgService` and
 * `OrgChartService` views and the request records of `ReorgController` / `OrgChartController` 1:1.
 *
 * Lifecycle: DRAFT → PENDING_APPROVAL (workflow core.REORG) → SCHEDULED → ACTIVATING (People moves employees) →
 * ACTIVE | ACTIVATED_WITH_ERRORS; or REJECTED / CANCELLED. Writes on a draft send its `version`.
 */

export type ReorgStatus =
  | 'DRAFT'
  | 'PENDING_APPROVAL'
  | 'SCHEDULED'
  | 'ACTIVATING'
  | 'ACTIVE'
  | 'ACTIVATED_WITH_ERRORS'
  | 'REJECTED'
  | 'CANCELLED';

export type ChangeType =
  | 'CREATE'
  | 'RENAME'
  | 'MOVE'
  | 'MERGE'
  | 'SPLIT'
  | 'DISSOLVE'
  | 'CHANGE_MANAGER'
  | 'CHANGE_COST_CENTRE'
  | 'CHANGE_ATTRIBUTES';

export const CHANGE_TYPES: ChangeType[] = [
  'CREATE',
  'RENAME',
  'MOVE',
  'MERGE',
  'SPLIT',
  'DISSOLVE',
  'CHANGE_MANAGER',
  'CHANGE_COST_CENTRE',
  'CHANGE_ATTRIBUTES',
];

export interface ReorgChange {
  id: UUID;
  seqNo: number;
  changeType: ChangeType | string;
  orgUnitId?: UUID | null;
  orgUnitCode?: string | null;
  orgUnitName?: string | null;
  targetOrgUnitId?: UUID | null;
  targetCode?: string | null;
  targetName?: string | null;
  newParentId?: UUID | null;
  newParentCode?: string | null;
  newParentName?: string | null;
  attributes?: Record<string, unknown> | null;
  status?: string | null;
  errorMessage?: string | null;
}

export interface ReorgMapping {
  id: UUID;
  changeId?: UUID | null;
  mappingType: 'POSITION' | 'EMPLOYEE' | string;
  positionId?: UUID | null;
  positionCode?: string | null;
  employmentId?: UUID | null;
  assignmentKey?: UUID | null;
  employeeNo?: string | null;
  employeeName?: string | null;
  fromOrgUnitId?: UUID | null;
  fromOrgUnitCode?: string | null;
  toOrgUnitId?: UUID | null;
  toOrgUnitCode?: string | null;
  toPositionId?: UUID | null;
  toPositionCode?: string | null;
  status?: string | null;
  errorMessage?: string | null;
}

export interface ReorgPackage {
  id: UUID;
  code: string;
  name: string;
  description?: string | null;
  effectiveDate: ISODate;
  legalEntityId?: UUID | null;
  legalEntityCode?: string | null;
  retro: boolean;
  retroReason?: string | null;
  status: ReorgStatus | string;
  workflowInstanceId?: UUID | null;
  impactSummary?: Record<string, unknown> | null;
  payrollLockedThrough?: ISODate | null;
  submittedAt?: string | null;
  decidedAt?: string | null;
  activatedAt?: string | null;
  mappingCompletedAt?: string | null;
  movedCount?: number | null;
  failedCount?: number | null;
  errorMessage?: string | null;
  cancelReason?: string | null;
  createdAt?: string | null;
  createdBy?: UUID | null;
  version: number;
  changes?: ReorgChange[] | null;
  mappings?: ReorgMapping[] | null;
}

export interface PackageRequest {
  code: string;
  name: string;
  description?: string | null;
  effectiveDate: ISODate;
  legalEntityId: UUID;
  version?: number;
}

export interface ChangeRequest {
  changeType: ChangeType;
  orgUnitId?: UUID | null;
  targetOrgUnitId?: UUID | null;
  newParentId?: UUID | null;
  attributes?: Record<string, unknown>;
}

export interface MappingRequest {
  mappingType: 'POSITION' | 'EMPLOYEE';
  positionId?: UUID | null;
  employmentId?: UUID | null;
  assignmentKey?: UUID | null;
  employeeNo?: string | null;
  employeeName?: string | null;
  fromOrgUnitId?: UUID | null;
  toOrgUnitId?: UUID | null;
  toPositionId?: UUID | null;
}

export interface PositionCandidate {
  positionId: UUID;
  code: string;
  title: string;
  holderCount: number;
  mappedTo?: UUID | null;
  closesIfUnmapped: boolean;
}

export interface EmployeeCandidate {
  employmentId: UUID;
  assignmentKey?: UUID | null;
  employeeNo?: string | null;
  displayName?: string | null;
  positionId?: UUID | null;
  mappedTo?: UUID | null;
  mappedToPosition?: UUID | null;
}

export interface MappingCandidates {
  orgUnitId: UUID;
  orgUnitCode: string;
  orgUnitName?: string | null;
  changeType: string;
  allowedTargets?: UUID[] | null;
  proposedTarget?: UUID | null;
  positions: PositionCandidate[];
  employees: EmployeeCandidate[];
}

export interface ImpactIssue {
  code: string;
  severity: 'BLOCKING' | 'WARNING' | string;
  message: string;
  orgUnitId?: UUID | null;
  seqNo?: number | null;
}

export interface UnitImpact {
  orgUnitId: UUID;
  code: string;
  name?: string | null;
  effect: string;
  positions: number;
  employees: number;
  openRequisitions: number;
  openWorkflowInstances: number;
  roleAssignments: number;
}

export interface Impact {
  packageId: UUID;
  effectiveDate: ISODate;
  retro: boolean;
  payrollLockedThrough?: ISODate | null;
  affectedUnits: number;
  affectedPositions: number;
  affectedEmployees: number;
  openRequisitions: number;
  openWorkflowInstances: number;
  scopedRoleAssignments: number;
  units: UnitImpact[];
  issues: ImpactIssue[];
  valid: boolean;
}

// ------------------------------------------------------------------------------------------------ org chart

export interface OrgChartUnit {
  id: UUID;
  code: string;
  name: string;
  nameEn?: string | null;
  parentId?: UUID | null;
  typeCode?: string | null;
  typeName?: string | null;
  depth: number;
  managerUserId?: UUID | null;
  managerName?: string | null;
  managerPositionId?: UUID | null;
  managerPositionCode?: string | null;
  managerPositionHolders?: string[] | null;
  positionCount: number;
  fteBudget: number;
  filledFte: number;
  vacantPositions: number;
  holderCount: number;
  inRecruitment: number;
}

export interface OrgChartHolder {
  employmentId: UUID;
  employeeNo?: string | null;
  displayName?: string | null;
  fte: number;
  photoDocumentId?: UUID | null;
}

export interface OrgChartPosition {
  id: UUID;
  code: string;
  title: string;
  orgUnitId: UUID;
  reportsToPositionId?: UUID | null;
  status: string;
  critical: boolean;
  fteBudget: number;
  filledFte: number;
  vacant: boolean;
  inRecruitment: number;
  holders: OrgChartHolder[];
}

export interface OrgChart {
  asOf: ISODate;
  withPositions: boolean;
  units: OrgChartUnit[];
  positions?: OrgChartPosition[] | null;
}

export const REORG_CODE_PATTERN = /^[A-Za-z0-9_.-]{1,40}$/;

const base = '/core/reorg-packages';

export const reorgApi = {
  list: (status?: string) => http.get<ReorgPackage[]>(base, { params: { status } }),
  get: (id: UUID) => http.get<ReorgPackage>(`${base}/${id}`),
  create: (body: PackageRequest) => http.post<ReorgPackage>(base, body),
  update: (id: UUID, body: PackageRequest) => http.put<ReorgPackage>(`${base}/${id}`, body),
  addChange: (id: UUID, body: ChangeRequest) => http.post<ReorgPackage>(`${base}/${id}/changes`, body),
  removeChange: (id: UUID, changeId: UUID) => http.delete<ReorgPackage>(`${base}/${id}/changes/${changeId}`),
  mappingCandidates: (id: UUID) => http.get<MappingCandidates[]>(`${base}/${id}/mapping-candidates`),
  saveMappings: (id: UUID, mappings: MappingRequest[]) =>
    http.put<ReorgPackage>(`${base}/${id}/mappings`, { mappings }),
  autoMap: (id: UUID) => http.post<ReorgPackage>(`${base}/${id}/mappings/auto`),
  impact: (id: UUID) => http.post<Impact>(`${base}/${id}/impact`),
  submit: (id: UUID, body: { retroReason?: string | null; version: number }) =>
    http.post<ReorgPackage>(`${base}/${id}/submit`, body),
  cancel: (id: UUID, body: { reason: string; version: number }) => http.post<ReorgPackage>(`${base}/${id}/cancel`, body),
  activate: (id: UUID) => http.post<ReorgPackage>(`${base}/${id}/activate`),
};

export const orgChartApi = {
  chart: (params: { asOf?: ISODate; root?: UUID; positions?: boolean }) =>
    http.get<OrgChart>('/core/org-chart', { params: { ...params } }),
};
