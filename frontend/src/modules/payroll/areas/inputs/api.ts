import { http, type ISODate, type UUID } from '@/shared/api';

export const TARGET_RUN_TYPES = ['REGULAR', 'OFFCYCLE', 'BONUS', 'FINAL_SETTLEMENT', 'CORRECTION'] as const;
export const INPUT_STATUSES = ['ACTIVE', 'CANCELLED', 'CONSUMED'] as const;

/** Core import type that loads variable inputs from Excel (`PAY_VARIABLE_INPUT`). */
export const IMPORT_TYPE = 'PAY_VARIABLE_INPUT';

/** `VariableInputService.RowInput`: an amount, or a quantity × an optional rate. */
export interface RowInput {
  employmentId?: UUID | null;
  employeeNo?: string | null;
  componentCode: string;
  qty?: number | null;
  rate?: number | null;
  amount?: number | null;
  effectiveDate?: ISODate | null;
  targetRunType?: string | null;
  sourceType?: string | null;
}

/** `VariableInputService.InputView`; `value` = amount, else qty × (rate or 1). */
export interface VariableInput {
  id: UUID;
  batchId: UUID;
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  componentCode: string;
  componentName: string;
  qty?: number | null;
  rate?: number | null;
  amount?: number | null;
  value?: number | null;
  effectiveDate?: ISODate | null;
  targetRunType: string;
  sourceType: string;
  status: 'ACTIVE' | 'CANCELLED' | 'CONSUMED';
  version: number;
}

export interface InputBatch {
  id: UUID;
  payPeriodId: UUID;
  source: 'MANUAL' | 'IMPORT' | 'API' | 'PEOPLE_EVENT' | 'RECURRING';
  importJobId?: UUID | null;
  rowCount: number;
  status: 'DRAFT' | 'VALIDATED' | 'APPLIED' | 'ROLLED_BACK' | 'LOCKED';
  appliedAt?: string | null;
  rolledBackAt?: string | null;
  version: number;
  rows?: VariableInput[] | null;
}

export interface InputChange {
  qty?: number | null;
  rate?: number | null;
  amount?: number | null;
  effectiveDate?: ISODate | null;
  version: number;
}

export const inputsApi = {
  list: (periodId: UUID, params: { employmentId?: UUID; status?: string }) =>
    http.get<VariableInput[]>(`/payroll/pay-periods/${periodId}/inputs`, { params: { ...params } }),
  enter: (periodId: UUID, rows: RowInput[]) => http.post<InputBatch>(`/payroll/pay-periods/${periodId}/inputs`, { rows }),
  batches: (periodId: UUID) => http.get<InputBatch[]>(`/payroll/pay-periods/${periodId}/input-batches`),
  change: (id: UUID, body: InputChange) => http.put<VariableInput>(`/payroll/inputs/${id}`, body),
  cancel: (id: UUID, version: number) => http.delete(`/payroll/inputs/${id}`, { params: { version } }),
  rollBack: (batchId: UUID, version: number) => http.post<InputBatch>(`/payroll/input-batches/${batchId}/rollback`, { version }),
};
