import { http, type ISODate, type UUID } from '@/shared/api';

/** `StructureRules.CODE` / `CompensationRules.CODE`. */
export const CODE_PATTERN = /^[A-Z][A-Z0-9_.-]{1,39}$/;
/** `StructureRules.CRITERION` (category / contract type codes). */
export const CRITERION_PATTERN = /^[A-Z0-9][A-Z0-9_.-]{0,39}$/;
/** `CompensationRules.STEP`. */
export const STEP_PATTERN = /^[A-Z0-9][A-Z0-9_.-]{0,19}$/;

export const SCALE_TYPES = ['AMOUNT', 'COEFFICIENT'] as const;
export type ScaleType = (typeof SCALE_TYPES)[number];

// ------------------------------------------------------------------------------------------------ structures

/** Assignment criteria; null = any. */
export interface Criteria {
  legalEntityId?: UUID | null;
  gradeId?: UUID | null;
  employeeCategoryCode?: string | null;
  workerCategoryCode?: string | null;
  contractTypeCode?: string | null;
  payGroupId?: UUID | null;
}

export interface StructureLine {
  id: UUID;
  componentId: UUID;
  componentCode: string;
  componentName: string;
  defaultAmount?: number | null;
  formulaId?: UUID | null;
  calcOrder: number;
  mandatory: boolean;
}

/** `SalaryStructureService.StructureView`; `validTo` exclusive. */
export interface Structure {
  id: UUID;
  code: string;
  name: string;
  criteria: Criteria;
  priority: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status: 'DRAFT' | 'ACTIVE' | 'INACTIVE';
  version: number;
  lines: StructureLine[];
}

export interface Resolution {
  asOf: ISODate;
  employmentId?: UUID | null;
  criteria: Criteria;
  structure?: Structure | null;
  matchedCodes: string[];
  ambiguous: boolean;
}

export interface StructureBody {
  code?: string | null;
  name: string;
  criteria: Criteria;
  priority: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version?: number | null;
}

export interface LineBody {
  componentId: UUID;
  defaultAmount?: number | null;
  formulaId?: UUID | null;
  calcOrder?: number | null;
  mandatory?: boolean | null;
}

const S = '/payroll/salary-structures';

export const structuresApi = {
  list: (status?: string) => http.get<Structure[]>(S, { params: { status } }),
  get: (id: UUID) => http.get<Structure>(`${S}/${id}`),
  create: (body: StructureBody) => http.post<Structure>(S, body),
  update: (id: UUID, body: StructureBody) => http.put<Structure>(`${S}/${id}`, body),
  lines: (id: UUID, lines: LineBody[], version: number) => http.put<Structure>(`${S}/${id}/lines`, { lines, version }),
  status: (id: UUID, status: 'ACTIVE' | 'INACTIVE', version: number) => http.post<Structure>(`${S}/${id}/status`, { status, version }),
  resolve: (params: Criteria & { employmentId?: UUID | null; date?: ISODate }) =>
    http.get<Resolution>(`${S}/resolve`, { params: { ...params } }),
};

// ------------------------------------------------------------------------------------------------ pay scales / bands

/** `CompensationCatalogueService.ScaleView`: AMOUNT steps carry amounts; COEFFICIENT steps × a base (legal key or amount). */
export interface PayScale {
  id: UUID;
  code: string;
  name: string;
  legalEntityId?: UUID | null;
  scaleType: ScaleType;
  baseParamKey?: string | null;
  baseAmount?: number | null;
  registeredRef?: string | null;
  status: 'DRAFT' | 'ACTIVE' | 'INACTIVE';
  version: number;
}

export interface ScaleStep {
  id: UUID;
  payScaleId: UUID;
  gradeId?: UUID | null;
  stepCode: string;
  stepNo: number;
  amount?: number | null;
  coefficient?: number | null;
  monthsToNextStep?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

export interface GradeBand {
  id: UUID;
  gradeId: UUID;
  legalEntityId?: UUID | null;
  min?: number | null;
  mid?: number | null;
  max?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

export interface ScaleBody {
  code?: string | null;
  name: string;
  legalEntityId?: UUID | null;
  scaleType: ScaleType;
  baseParamKey?: string | null;
  baseAmount?: number | null;
  registeredRef?: string | null;
  status?: string | null;
  version?: number | null;
}

export interface StepBody {
  gradeId?: UUID | null;
  stepCode: string;
  stepNo: number;
  amount?: number | null;
  coefficient?: number | null;
  monthsToNextStep?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  closePrevious: boolean;
}

export interface BandBody {
  gradeId: UUID;
  legalEntityId?: UUID | null;
  min?: number | null;
  mid?: number | null;
  max?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  closePrevious: boolean;
}

export const compensationApi = {
  scales: (status?: string) => http.get<PayScale[]>('/payroll/pay-scales', { params: { status } }),
  scale: (id: UUID) => http.get<PayScale>(`/payroll/pay-scales/${id}`),
  createScale: (body: ScaleBody) => http.post<PayScale>('/payroll/pay-scales', body),
  updateScale: (id: UUID, body: ScaleBody) => http.put<PayScale>(`/payroll/pay-scales/${id}`, body),
  steps: (id: UUID, asOf?: ISODate) => http.get<ScaleStep[]>(`/payroll/pay-scales/${id}/steps`, { params: { asOf } }),
  addStep: (id: UUID, body: StepBody) => http.post<ScaleStep>(`/payroll/pay-scales/${id}/steps`, body),
  bands: (gradeId?: UUID) => http.get<GradeBand[]>('/payroll/grade-bands', { params: { gradeId } }),
  addBand: (body: BandBody) => http.post<GradeBand>('/payroll/grade-bands', body),
};
