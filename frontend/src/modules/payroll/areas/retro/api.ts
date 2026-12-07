import { http, type ISODate, type UUID } from '@/shared/api';

/** Retro case statuses (`pay.retro_case`). */
export const RETRO_STATUSES = ['DETECTED', 'INCLUDED', 'PAID', 'CANCELLED'] as const;

/** `RetroService.CaseView`: one employment × origin period to recalculate "as known now". */
export interface RetroCase {
  id: UUID;
  employmentId: UUID;
  personId: UUID;
  legalEntityId: UUID;
  originRunId?: UUID | null;
  originPayPeriodId?: UUID | null;
  originPeriodMonth: ISODate;
  /** e.g. ATTENDANCE, LEGAL_PACK, PRIMARY_EMPLOYMENT, SALARY… */
  causes: string[];
  causeRefs: Record<string, unknown>[];
  status: string;
  targetRunId?: UUID | null;
  detectedAt: string;
  resolvedAt?: string | null;
  note?: string | null;
  version: number;
}

export interface DetectResult {
  detected: number;
  cases: RetroCase[];
}

/** `RetroService.ItemView`: one component's delta of a retro case, paid by the target run. */
export interface RetroItem {
  id: UUID;
  caseId: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  originMonth: ISODate;
  originRunId?: UUID | null;
  componentCode: string;
  original: number;
  recalculated: number;
  delta: number;
  taxableDelta?: number | null;
  cause?: string | null;
  targetRunId?: UUID | null;
  status: string;
}

export const retroApi = {
  detect: (legalEntityId?: UUID) => http.post<DetectResult>('/payroll/retro/detect', { legalEntityId: legalEntityId ?? null }),
  cases: (p: { legalEntityId?: UUID; employmentId?: UUID; status?: string; targetRunId?: UUID }) =>
    http.get<RetroCase[]>('/payroll/retro/cases', { params: { ...p } }),
  report: (p: { targetRunId?: UUID; legalEntityId?: UUID; fromMonth?: ISODate; toMonth?: ISODate }) =>
    http.get<RetroItem[]>('/payroll/retro/report', { params: { ...p } }),
  cancel: (id: UUID, reason: string) => http.post<RetroCase>(`/payroll/retro/cases/${id}/cancel`, { reason }),
};
