import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

// ------------------------------------------------------------------------------------------------ codes

/** SEMI_MONTHLY is Phase 2 (BR-PAY-008 'C'); the backend refuses it for now. */
export const FREQUENCIES = ['MONTHLY'] as const;
/** BR-PAY-009 standard-day method. */
export const STD_DAY_METHODS = ['FIXED_DAYS', 'SCHEDULE_DAYS', 'CALENDAR_DAYS', 'FIXED_HOURS'] as const;
export type StdDayMethod = (typeof STD_DAY_METHODS)[number];
/** Methods that need a value (days or hours). */
export const METHODS_WITH_VALUE: StdDayMethod[] = ['FIXED_DAYS', 'FIXED_HOURS'];

export const CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,39}$/;

// ------------------------------------------------------------------------------------------------ records

/** `PayGroupService.PayGroupView`; period days are days of month, offsets are working days after the period end. */
export interface PayGroup {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  legalEntityId: UUID;
  frequency: string;
  periodStartDay: number;
  attendanceCutoffDay?: number | null;
  otCutoffDay?: number | null;
  payDay: number;
  payDayMonthOffset: number;
  attCloseOffsetWd: number;
  approvalOffsetWd: number;
  stdDayMethod: StdDayMethod;
  stdDayValue?: number | null;
  payerBankAccountId?: UUID | null;
  approvalFlowCode?: string | null;
  payslipTemplateCode?: string | null;
  confidential: boolean;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
  /** A run used the group: the period structure (start day, frequency) is locked. */
  structureLocked: boolean;
}

export interface SaveResult {
  group: PayGroup;
  republishedYears: number[];
}

export interface MethodChangeResult {
  group: PayGroup;
  effectiveFrom: ISODate;
  periodIds: UUID[];
}

/** `PayCalendarService.PeriodView`; period end inclusive. */
export interface PayPeriod {
  id: UUID;
  periodMonth: ISODate;
  periodStart: ISODate;
  periodEnd: ISODate;
  attendanceCutoffDate?: ISODate | null;
  otPeriodStart?: ISODate | null;
  otPeriodEnd?: ISODate | null;
  attCloseDeadline?: ISODate | null;
  approvalDeadline?: ISODate | null;
  payDate: ISODate;
  stdDayMethod: StdDayMethod;
  stdDayValue?: number | null;
  status: 'OPEN' | 'INPUT_CUTOFF' | 'CLOSED';
  usedByRun: boolean;
  warnings: string[];
}

export interface PayCalendar {
  id: UUID;
  payGroupId: UUID;
  calendarYear: number;
  status: 'DRAFT' | 'PUBLISHED' | 'SUPERSEDED';
  publishedAt?: ISOInstant | null;
  version: number;
  periods: PayPeriod[];
  warnings: string[];
}

export interface AccessEntry {
  payGroupId: UUID;
  userAccountId: UUID;
  note?: string | null;
  grantedAt: ISOInstant;
  grantedBy?: UUID | null;
}

export interface AccessList {
  payGroupId: UUID;
  confidential: boolean;
  users: AccessEntry[];
}

/** `LegalEntityPayLocks.Status`. */
export interface LockStatus {
  legalEntityId: UUID;
  asOf: ISODate;
  lockedThrough?: ISODate | null;
  locked: boolean;
  unlocking: boolean;
  groups: {
    payGroupId: UUID;
    payGroupCode: string;
    lockedThrough?: ISODate | null;
    lockedStatus?: string | null;
    unlocking: boolean;
    unlockingFrom?: ISODate | null;
  }[];
}

/** Core `LegalEntityBankAccountService.AccountView`. */
export interface BankAccount {
  id: UUID;
  bankCode: string;
  bankShortName?: string | null;
  accountNoLast4: string;
  accountName?: string | null;
  isDefault: boolean;
  status: string;
}

// ------------------------------------------------------------------------------------------------ assignment

/** `PayGroupAssignmentService.RuleView`; `validTo` exclusive. */
export interface AssignmentRule {
  id: UUID;
  payGroupId: UUID;
  payGroupCode: string;
  legalEntityId: UUID;
  workerCategoryCode?: string | null;
  employeeCategoryCode?: string | null;
  locationId?: UUID | null;
  priority: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

export interface Assignment {
  id: UUID;
  employmentId: UUID;
  payGroupId: UUID;
  payGroupCode: string;
  legalEntityId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  source: 'RULE' | 'MANUAL' | 'OPENING_LOAD';
  ruleId?: UUID | null;
  reasonCode?: string | null;
  status: 'ACTIVE' | 'CANCELLED';
  version: number;
}

export interface Unassigned {
  employmentId: UUID;
  legalEntityId: UUID;
  employeeNo: string;
  fullName: string;
  status: string;
  hireDate?: ISODate | null;
}

export interface BatchResult {
  asOf: ISODate;
  assigned: { employmentId: UUID; outcome: 'ASSIGNED' | 'UNCHANGED' | 'KEPT_OVERRIDE' | 'NO_MATCHING_RULE'; from?: ISODate | null; changed: Assignment[] }[];
  unmatched: Unassigned[];
}

// ------------------------------------------------------------------------------------------------ requests

export interface PayGroupBody {
  code?: string | null;
  nameVi: string;
  nameEn?: string | null;
  legalEntityId: UUID;
  frequency: string;
  periodStartDay: number;
  attendanceCutoffDay?: number | null;
  otCutoffDay?: number | null;
  payDay: number;
  payDayMonthOffset: number;
  attCloseOffsetWd: number;
  approvalOffsetWd: number;
  stdDayMethod: StdDayMethod;
  stdDayValue?: number | null;
  payerBankAccountId?: UUID | null;
  approvalFlowCode?: string | null;
  payslipTemplateCode?: string | null;
  confidential: boolean;
  status?: string | null;
  version?: number | null;
}

export interface RuleBody {
  payGroupId: UUID;
  workerCategoryCode?: string | null;
  employeeCategoryCode?: string | null;
  locationId?: UUID | null;
  priority: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status?: string | null;
  version?: number | null;
}

export interface AssignBody {
  employmentId: UUID;
  payGroupId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reasonCode?: string | null;
}

const G = '/payroll/pay-groups';

export const payGroupsApi = {
  list: (params: { legalEntityId?: UUID; status?: string }) => http.get<PayGroup[]>(G, { params }),
  get: (id: UUID) => http.get<PayGroup>(`${G}/${id}`),
  create: (body: PayGroupBody) => http.post<PayGroup>(G, body),
  update: (id: UUID, body: PayGroupBody) => http.put<SaveResult>(`${G}/${id}`, body),
  changeStdDayMethod: (id: UUID, body: { stdDayMethod: StdDayMethod; stdDayValue?: number | null; effectiveFrom: ISODate; version: number }) =>
    http.post<MethodChangeResult>(`${G}/${id}/std-day-method`, body),
  calendars: (id: UUID) => http.get<PayCalendar[]>(`${G}/${id}/calendars`),
  generate: (id: UUID, year: number) => http.post<PayCalendar>(`${G}/${id}/calendars/${year}/generate`),
  publish: (id: UUID, year: number) => http.post<PayCalendar>(`${G}/${id}/calendars/${year}/publish`),
  access: (id: UUID) => http.get<AccessList>(`${G}/${id}/access`),
  grant: (id: UUID, body: { userAccountId: UUID; note?: string | null }) => http.post<AccessList>(`${G}/${id}/access`, body),
  revoke: (id: UUID, userAccountId: UUID) => http.delete<void>(`${G}/${id}/access/${userAccountId}`),
  lockStatus: (legalEntityId: UUID, asOf: ISODate) =>
    http.get<LockStatus>(`/payroll/legal-entities/${legalEntityId}/lock-status`, { params: { asOf } }),
  bankAccounts: (legalEntityId: UUID) => http.get<BankAccount[]>(`/core/legal-entities/${legalEntityId}/bank-accounts`),

  rules: (params: { legalEntityId?: UUID; payGroupId?: UUID }) => http.get<AssignmentRule[]>('/payroll/pay-group-rules', { params }),
  createRule: (body: RuleBody) => http.post<AssignmentRule>('/payroll/pay-group-rules', body),
  updateRule: (id: UUID, body: RuleBody) => http.put<AssignmentRule>(`/payroll/pay-group-rules/${id}`, body),
  assignments: (employmentId: UUID, withCancelled: boolean) =>
    http.get<Assignment[]>('/payroll/pay-group-assignments', { params: { employmentId, withCancelled } }),
  unassigned: (params: { legalEntityId?: UUID; asOf?: ISODate }) =>
    http.get<Unassigned[]>('/payroll/pay-group-assignments/unassigned', { params }),
  assign: (body: AssignBody) => http.post<Assignment[]>('/payroll/pay-group-assignments', body),
  cancelAssignment: (id: UUID) => http.post<Assignment[]>(`/payroll/pay-group-assignments/${id}/cancel`),
  applyRules: (body: { legalEntityId: UUID; asOf?: ISODate | null }) =>
    http.post<BatchResult>('/payroll/pay-group-assignments/apply-rules', body),
};
