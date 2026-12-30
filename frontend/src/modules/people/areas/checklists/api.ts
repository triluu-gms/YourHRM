import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** `hr.checklist.event_type`. */
export type ChecklistEvent = 'ONBOARDING' | 'OFFBOARDING' | 'TRANSFER';
export const CHECKLIST_EVENTS: ChecklistEvent[] = ['ONBOARDING', 'OFFBOARDING', 'TRANSFER'];
export type TaskStatus = 'OPEN' | 'DONE' | 'WAIVED';

/** `ChecklistRules.Progress`. */
export interface Progress {
  total: number;
  done: number;
  open: number;
  overdue: number;
  mandatoryOpen: number;
  clearanceTotal: number;
  clearanceOpen: number;
}

/** `ChecklistService.TaskView`. */
export interface TaskView {
  id: UUID;
  seq: number;
  title: string;
  description?: string | null;
  category?: string | null;
  ownerRoleCode?: string | null;
  dueDate?: ISODate | null;
  mandatory: boolean;
  requiresAttachment: boolean;
  documentId?: UUID | null;
  status: TaskStatus;
  note?: string | null;
  waiveReason?: string | null;
  completedAt?: ISOInstant | null;
  overdue: boolean;
  canAct: boolean;
  version: number;
}

/** `ChecklistService.ChecklistView`. */
export interface ChecklistView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  eventType: ChecklistEvent;
  title?: string | null;
  anchorDate?: ISODate | null;
  status: 'OPEN' | 'COMPLETED' | 'CANCELLED';
  progress: Progress;
  tasks: TaskView[];
  version: number;
}

/** `ChecklistService.ChecklistSummary`. */
export interface ChecklistSummary {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  eventType: ChecklistEvent;
  title?: string | null;
  anchorDate?: ISODate | null;
  status: 'OPEN' | 'COMPLETED' | 'CANCELLED';
  progress: Progress;
  nextDueDate?: ISODate | null;
}

export interface Dashboard {
  countsByEvent: Record<ChecklistEvent, { open: number; overdue: number; completed: number }>;
  checklists: ChecklistSummary[];
}

export interface DashboardParams {
  eventType?: ChecklistEvent;
  overdueOnly?: boolean;
  includeClosed?: boolean;
}

/** `TaskDefinition.CATEGORIES`; CLEARANCE tasks are the department sign-offs of an offboarding (BR-PPL-062). */
export type TaskCategory = 'GENERAL' | 'CLEARANCE' | 'ASSET' | 'DOCUMENT' | 'ACCESS' | 'TRAINING';
export const TASK_CATEGORIES: TaskCategory[] = ['GENERAL', 'CLEARANCE', 'ASSET', 'DOCUMENT', 'ACCESS', 'TRAINING'];
/** Built-in owners; any other Core role code (IT, FINANCE, ADMIN…) means every holder of that role in scope. */
export const BUILTIN_OWNERS = ['HR', 'MANAGER', 'EMPLOYEE'] as const;

/** `TaskDefinition` (one task of a template); `dueOffsetDays` from the anchor date, negative = before (±365). */
export interface TaskDefinition {
  title: string;
  description?: string | null;
  ownerRole: string;
  dueOffsetDays: number;
  mandatory: boolean;
  requiresAttachment: boolean;
  category: TaskCategory;
}

/** `ChecklistTemplateService.TemplateView`; empty legal entity / category = applies to all. */
export interface ChecklistTemplateView {
  id: UUID;
  code?: string | null;
  eventType: ChecklistEvent;
  legalEntityId?: UUID | null;
  employeeCategoryCode?: string | null;
  name: string;
  nameEn?: string | null;
  description?: string | null;
  tasks: TaskDefinition[];
  active: boolean;
  updatedAt?: ISOInstant | null;
  version: number;
}

/** `ChecklistTemplateService.TemplateRequest` (`version` required on update). */
export interface ChecklistTemplateRequest {
  code?: string | null;
  eventType: ChecklistEvent;
  legalEntityId?: UUID | null;
  employeeCategoryCode?: string | null;
  name: string;
  nameEn?: string | null;
  description?: string | null;
  tasks: Partial<TaskDefinition>[];
  active?: boolean | null;
  version?: number | null;
}

/** `invalid-tasks` problem extension: `index` -1 = the list as a whole. */
export interface TaskProblem {
  index: number;
  field: string;
  message: string;
}

/** `ChecklistController.OpenRequest`: no template = the most specific active one. */
export interface OpenChecklistRequest {
  eventType: ChecklistEvent;
  templateId?: UUID | null;
  anchorDate?: ISODate | null;
}

/** `ChecklistService.NewTask` (an ad-hoc task on a live checklist). */
export interface NewTaskRequest {
  title: string;
  description?: string | null;
  ownerRole?: string | null;
  ownerUserId?: UUID | null;
  dueDate?: ISODate | null;
  mandatory?: boolean | null;
  requiresAttachment?: boolean | null;
  category?: TaskCategory | null;
}

export const checklistTemplateApi = {
  list: (eventType?: ChecklistEvent) =>
    http.get<ChecklistTemplateView[]>('/people/checklist-templates', { params: { eventType } }),
  get: (id: UUID) => http.get<ChecklistTemplateView>(`/people/checklist-templates/${id}`),
  create: (body: ChecklistTemplateRequest) => http.post<ChecklistTemplateView>('/people/checklist-templates', body),
  update: (id: UUID, body: ChecklistTemplateRequest) => http.put<ChecklistTemplateView>(`/people/checklist-templates/${id}`, body),
};

export const checklistApi = {
  dashboard: (params: DashboardParams) => http.get<Dashboard>('/people/checklists/dashboard', { params: { ...params } }),
  get: (id: UUID) => http.get<ChecklistView>(`/people/checklists/${id}`),
  complete: (taskId: UUID, version: number, note?: string) =>
    http.post<ChecklistView>(`/people/checklist-tasks/${taskId}/complete`, { version, note: note ?? null }),
  waive: (taskId: UUID, version: number, reason: string) =>
    http.post<ChecklistView>(`/people/checklist-tasks/${taskId}/waive`, { version, reason }),
  forEmployment: (employmentId: UUID) => http.get<ChecklistView[]>(`/people/employments/${employmentId}/checklists`),
  open: (employmentId: UUID, body: OpenChecklistRequest) =>
    http.post<ChecklistView>(`/people/employments/${employmentId}/checklists`, body),
  addTask: (checklistId: UUID, body: NewTaskRequest) => http.post<ChecklistView>(`/people/checklists/${checklistId}/tasks`, body),
  cancel: (checklistId: UUID, version: number, reason: string) =>
    http.post<ChecklistView>(`/people/checklists/${checklistId}/cancel`, { version, reason }),
};
