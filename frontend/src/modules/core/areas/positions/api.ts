import { http, type ISODate, type UUID } from '@/shared/api';

/*
 * Positions (BR-CORE-022..024). Types mirror `PositionService` views and `PositionController` request records 1:1.
 * A position is an effective-dated, budgeted headcount slot: versions cover `[validFrom, validTo)`; a change "from
 * date D" corrects the version starting on D or splits the covering one. Writes send the anchor `version` they read
 * (409 `stale-version` otherwise).
 */

export type PositionStatus = 'PROPOSED' | 'ACTIVE' | 'FROZEN' | 'CLOSED';
export const POSITION_STATUSES: PositionStatus[] = ['PROPOSED', 'ACTIVE', 'FROZEN', 'CLOSED'];

/** `PositionService.PositionView`. */
export interface Position {
  id: UUID;
  code: string;
  versionId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  title: string;
  titleOverride?: string | null;
  jobTitleId: UUID;
  jobTitleCode?: string | null;
  jobTitleName?: string | null;
  orgUnitId: UUID;
  orgUnitCode?: string | null;
  orgUnitName?: string | null;
  legalEntityId: UUID;
  legalEntityCode?: string | null;
  locationId?: UUID | null;
  locationCode?: string | null;
  costCentreId?: UUID | null;
  costCentreCode?: string | null;
  reportsToPositionId?: UUID | null;
  reportsToCode?: string | null;
  gradeMinId?: UUID | null;
  gradeMinCode?: string | null;
  gradeMaxId?: UUID | null;
  gradeMaxCode?: string | null;
  fteBudget: number;
  status: PositionStatus | string;
  critical: boolean;
  reorgPackageId?: UUID | null;
  version: number;
}

/** `PositionController.AttributesRequest`. */
export interface PositionAttributes {
  titleOverride?: string | null;
  jobTitleId: UUID;
  orgUnitId: UUID;
  locationId?: UUID | null;
  costCentreId?: UUID | null;
  reportsToPositionId?: UUID | null;
  gradeMinId?: UUID | null;
  gradeMaxId?: UUID | null;
  fteBudget: number;
  status: PositionStatus;
  critical?: boolean;
}

export interface CreatePositionRequest {
  code: string;
  validFrom?: ISODate | null;
  attributes: PositionAttributes;
}

export interface ChangePositionRequest {
  effectiveFrom: ISODate;
  attributes: PositionAttributes;
  version: number;
}

export interface PositionStatusRequest {
  effectiveFrom: ISODate;
  status: PositionStatus;
  version: number;
}

/** `PositionHolders.Holder` (filled by People). */
export interface PositionHolder {
  employmentId: UUID;
  employeeNo?: string | null;
  displayName?: string | null;
  fte: number;
  assignmentType?: string | null;
  photoDocumentId?: UUID | null;
}

/** `PositionService.Occupancy`. */
export interface Occupancy {
  positionId: UUID;
  code: string;
  title: string;
  orgUnitId: UUID;
  orgUnitName?: string | null;
  status: string;
  critical: boolean;
  fteBudget: number;
  filledFte: number;
  vacantFte: number;
  holderCount: number;
  inRecruitment: number;
  overFilled: boolean;
  holders?: PositionHolder[] | null;
}

/** `PositionService.OccupancyReport`. */
export interface OccupancyReport {
  asOf: ISODate;
  fteBudget: number;
  filledFte: number;
  vacantFte: number;
  inRecruitment: number;
  positions: number;
  vacantPositions: number;
  rows: Occupancy[];
}

/** `Positions.ControlResult` (BR-CORE-023). */
export interface ControlResult {
  mode: 'OFF' | 'SOFT' | 'STRICT' | string;
  decision: 'OK' | 'WARN' | 'BLOCK' | string;
  reasons: string[];
  fteBudget?: number | null;
  filledFte?: number | null;
  remainingFte?: number | null;
  requestedFte?: number | null;
  asOf?: ISODate | null;
  positionId?: UUID | null;
  positionOrgUnitId?: UUID | null;
  positionLegalEntityId?: UUID | null;
  positionStatus?: PositionStatus | null;
}

export interface PositionListParams {
  asOf?: ISODate;
  orgUnitId?: UUID;
  includeSubtree?: boolean;
  legalEntityId?: UUID;
  status?: string;
  q?: string;
}

export interface OccupancyParams {
  asOf?: ISODate;
  orgUnitId?: UUID;
  legalEntityId?: UUID;
  holders?: boolean;
}

/** Mirrors the backend `@Pattern` of the position code. */
export const POSITION_CODE_PATTERN = /^[A-Za-z0-9_.-]{1,40}$/;

export const positionsApi = {
  list: (params: PositionListParams) => http.get<Position[]>('/core/positions', { params: { ...params } }),
  occupancy: (params: OccupancyParams) =>
    http.get<OccupancyReport>('/core/positions/occupancy', { params: { ...params } }),
  controlCheck: (params: { legalEntityId: UUID; positionId?: UUID; fte?: number; from?: ISODate }) =>
    http.get<ControlResult>('/core/positions/control-check', { params: { ...params } }),
  get: (id: UUID, asOf?: ISODate) => http.get<Position>(`/core/positions/${id}`, { params: { asOf } }),
  history: (id: UUID) => http.get<Position[]>(`/core/positions/${id}/versions`),
  holders: (id: UUID, asOf?: ISODate) =>
    http.get<PositionHolder[]>(`/core/positions/${id}/holders`, { params: { asOf } }),
  create: (body: CreatePositionRequest) => http.post<Position>('/core/positions', body),
  changeFrom: (id: UUID, body: ChangePositionRequest) => http.post<Position>(`/core/positions/${id}/versions`, body),
  changeStatus: (id: UUID, body: PositionStatusRequest) => http.post<Position>(`/core/positions/${id}/status`, body),
  removePlannedVersion: (id: UUID, versionId: UUID, version: number) =>
    http.delete<Position>(`/core/positions/${id}/versions/${versionId}`, { params: { version } }),
};

// ------------------------------------------------------------------------------------------------ headcount proposals

/** CORE-P2-08: `HeadcountProposalService.LineView` line statuses. */
export type ProposalLineStatus = 'PENDING' | 'APPLIED' | 'UNCHANGED' | 'DISMISSED' | 'NO_POSITION' | 'FAILED';
export type ProposalStatus = 'PENDING' | 'APPLIED' | 'DISMISSED' | 'SUPERSEDED';
export const PROPOSAL_STATUSES: ProposalStatus[] = ['PENDING', 'APPLIED', 'DISMISSED', 'SUPERSEDED'];

/** `HeadcountProposalService.LineView`: one staffing-plan line; `plannedFte` is absolute (the new budget). */
export interface HeadcountProposalLine {
  id: UUID;
  planLineId: UUID;
  orgUnitId?: UUID | null;
  orgUnitName?: string | null;
  positionId?: UUID | null;
  positionCode?: string | null;
  positionTitle?: string | null;
  proposedPositionRef?: string | null;
  plannedHc: number;
  plannedFte: number;
  currentFte?: number | null;
  status: ProposalLineStatus | string;
  appliedAt?: string | null;
  errorMessage?: string | null;
  /** Job title and grade the plan line carries (prefill the new position of a NO_POSITION line, CORE-P2-32). */
  jobTitleId?: UUID | null;
  gradeId?: UUID | null;
}

/** `HeadcountProposalService.ProposalView` (lines only in the detail). */
export interface HeadcountProposal {
  id: UUID;
  planId: UUID;
  planCode: string;
  planVersion: number;
  supersededPlanId?: UUID | null;
  legalEntityId: UUID;
  legalEntityCode?: string | null;
  effectiveDate: ISODate;
  periodEnd?: ISODate | null;
  status: ProposalStatus | string;
  createdAt: string;
  decidedAt?: string | null;
  decidedBy?: UUID | null;
  decidedByName?: string | null;
  decisionNote?: string | null;
  lineCount: number;
  changeCount: number;
  version: number;
  lines: HeadcountProposalLine[];
}

/** `HeadcountProposalController.ApplyRequest`: no `lineIds` = every pending line. */
export interface ApplyProposalRequest {
  lineIds?: UUID[];
  note?: string | null;
  version: number;
}

export interface DismissProposalRequest {
  reason: string;
  version: number;
}

export const headcountProposalsApi = {
  list: (status?: string) => http.get<HeadcountProposal[]>('/core/headcount-proposals', { params: { status } }),
  get: (id: UUID) => http.get<HeadcountProposal>(`/core/headcount-proposals/${id}`),
  apply: (id: UUID, body: ApplyProposalRequest) =>
    http.post<HeadcountProposal>(`/core/headcount-proposals/${id}/apply`, body),
  dismiss: (id: UUID, body: DismissProposalRequest) =>
    http.post<HeadcountProposal>(`/core/headcount-proposals/${id}/dismiss`, body),
};
