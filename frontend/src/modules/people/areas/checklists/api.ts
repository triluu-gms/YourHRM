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

export const checklistApi = {
  dashboard: (params: DashboardParams) => http.get<Dashboard>('/people/checklists/dashboard', { params: { ...params } }),
  get: (id: UUID) => http.get<ChecklistView>(`/people/checklists/${id}`),
  complete: (taskId: UUID, version: number, note?: string) =>
    http.post<ChecklistView>(`/people/checklist-tasks/${taskId}/complete`, { version, note: note ?? null }),
  waive: (taskId: UUID, version: number, reason: string) =>
    http.post<ChecklistView>(`/people/checklist-tasks/${taskId}/waive`, { version, reason }),
};
