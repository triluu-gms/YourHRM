import { type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/** Statutory template authoring, operator side (BR-SAAS-052, US-SAAS-050): `PlatformStatutoryTemplatesController`. */

export type TemplateStatus = 'DRAFT' | 'APPROVED' | 'PUBLISHED' | 'SUPERSEDED' | 'WITHDRAWN';
export type OutputFormat = 'XML' | 'XLSX' | 'PDF' | 'CSV';
export const OUTPUT_FORMATS: OutputFormat[] = ['XML', 'XLSX', 'PDF', 'CSV'];
export const OWNER_MODULES = ['core', 'hr', 'att', 'pay', 'rec'] as const;
export const FIELD_SECTIONS = ['HEADER', 'ROW'] as const;
export const FIELD_TYPES = ['TEXT', 'NUMBER', 'DATE'] as const;

/** `saas.api.StatutoryTemplates.Field`: one mapped field of the form. */
export interface TemplateField {
  key: string;
  labelVi: string;
  labelEn: string;
  section: 'HEADER' | 'ROW';
  type: 'TEXT' | 'NUMBER' | 'DATE';
  required: boolean;
  maxLength?: number | null;
  pattern?: string | null;
  target?: string | null;
}

/** `TemplateRows.TemplateRow`. */
export interface TemplateRow {
  id: UUID;
  formCode: string;
  templateVersion: string;
  ownerModule: string;
  titleVi: string;
  titleEn: string;
  outputFormat: OutputFormat;
  validFrom: ISODate;
  validTo?: ISODate | null;
  fields: TemplateField[];
  xsd?: string | null;
  legalReferences: unknown;
  status: TemplateStatus;
  contentSha256?: string | null;
  createdAt: ISOInstant;
  createdBy: UUID;
  approvedAt?: ISOInstant | null;
  approvedBy?: UUID | null;
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
  version: number;
}

/** `StatutoryTemplateAuthoringService.Draft`. */
export interface TemplateDraft {
  formCode: string;
  templateVersion: string;
  ownerModule: string;
  titleVi: string;
  titleEn: string;
  outputFormat: OutputFormat;
  validFrom: ISODate;
  validTo?: ISODate | null;
  fields: TemplateField[];
  xsd?: string | null;
  legalReferences?: unknown;
}

/** `StatutoryTemplateAuthoringService.PublishResult`. */
export interface TemplatePublishResult {
  template: TemplateRow;
  closed: UUID[];
  superseded: UUID[];
}

const BASE = '/platform/statutory-templates';

export const templatesApi = {
  list: (formCode?: string) => http.get<TemplateRow[]>(BASE, { params: { formCode } }),
  get: (id: UUID) => http.get<TemplateRow>(`${BASE}/${id}`),
  create: (body: TemplateDraft) => http.post<TemplateRow>(BASE, body),
  update: (id: UUID, body: TemplateDraft) => http.put<TemplateRow>(`${BASE}/${id}`, body),
  delete: (id: UUID) => http.delete(`${BASE}/${id}`),
  approve: (id: UUID) => http.post<TemplateRow>(`${BASE}/${id}/approve`),
  returnToDraft: (id: UUID) => http.post<TemplateRow>(`${BASE}/${id}/return-to-draft`),
  publish: (id: UUID) => http.post<TemplatePublishResult>(`${BASE}/${id}/publish`),
  withdraw: (id: UUID) => http.post<TemplateRow>(`${BASE}/${id}/withdraw`),
};

/** The draft of an existing template (for an edit). */
export function toDraft(t: TemplateRow): TemplateDraft {
  return {
    formCode: t.formCode,
    templateVersion: t.templateVersion,
    ownerModule: t.ownerModule,
    titleVi: t.titleVi,
    titleEn: t.titleEn,
    outputFormat: t.outputFormat,
    validFrom: t.validFrom,
    validTo: t.validTo ?? null,
    fields: t.fields,
    xsd: t.xsd ?? null,
    legalReferences: t.legalReferences,
  };
}
