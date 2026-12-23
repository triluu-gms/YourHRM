import { http, type ISODate, type UUID } from '@/shared/api';

export type CaseStatus = 'OPEN' | 'HEARING' | 'PENDING_APPROVAL' | 'DECIDED' | 'EXPUNGED' | 'CLOSED' | 'CANCELLED';
export const CASE_STATUSES: CaseStatus[] = ['OPEN', 'HEARING', 'PENDING_APPROVAL', 'DECIDED', 'EXPUNGED', 'CANCELLED'];
export type ViolationCategory = 'GENERAL' | 'FINANCE_ASSET_SECRET';
export const VIOLATION_CATEGORIES: ViolationCategory[] = ['GENERAL', 'FINANCE_ASSET_SECRET'];
/** `DisciplineRules.SANCTIONS`: no fine or pay cut exists (Labour Code art. 127). */
export type Sanction = 'REPRIMAND' | 'EXTEND_RAISE' | 'DEMOTION' | 'DISMISSAL';
export type RewardType = 'CASH' | 'CERTIFICATE' | 'TITLE' | 'IN_KIND';
export const REWARD_TYPES: RewardType[] = ['CASH', 'CERTIFICATE', 'TITLE', 'IN_KIND'];
export type RewardLevel = 'COMPANY' | 'STATE' | 'OTHER';
export const REWARD_LEVELS: RewardLevel[] = ['COMPANY', 'STATE', 'OTHER'];
export type RewardStatus = 'DRAFT' | 'PENDING_APPROVAL' | 'APPROVED' | 'PAID' | 'CANCELLED';

/** `DisciplineService.CaseView` (the fields the list shows). */
export interface CaseView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  violationDate: ISODate;
  violationCategory: ViolationCategory;
  ruleReference?: string | null;
  description?: string | null;
  limitationDeadline?: ISODate | null;
  sanctionCode?: Sanction | null;
  decisionNo?: string | null;
  expungeDate?: ISODate | null;
  status: CaseStatus;
  version: number;
}

export interface NewCase {
  employmentId: UUID;
  violationDate: ISODate;
  violationCategory: ViolationCategory;
  ruleReference?: string | null;
  description: string;
}

/** `RewardService.RewardView`; `amount` is null and `amountMasked` true without `hr.compensation.view`. */
export interface RewardView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  rewardType: RewardType;
  rewardLevel: RewardLevel;
  title: string;
  amount?: number | null;
  amountMasked: boolean;
  currencyCode: string;
  taxable: boolean;
  targetPayMonth?: ISODate | null;
  decisionNo?: string | null;
  status: RewardStatus;
  version: number;
}

export interface NewReward {
  employmentId: UUID;
  rewardType: RewardType;
  rewardLevel: RewardLevel;
  title: string;
  amount?: number | null;
  taxable: boolean;
  targetPayMonth?: ISODate | null;
}

export const disciplineApi = {
  cases: (status?: CaseStatus) => http.get<CaseView[]>('/people/discipline-cases', { params: { status } }),
  openCase: (body: NewCase) => http.post<CaseView>('/people/discipline-cases', body),
  rewards: (status?: RewardStatus) => http.get<RewardView[]>('/people/rewards', { params: { status } }),
  createReward: (body: NewReward) => http.post<RewardView>('/people/rewards', body),
  submitReward: (id: UUID, version: number) => http.post<RewardView>(`/people/rewards/${id}/submit`, { version }),
};
