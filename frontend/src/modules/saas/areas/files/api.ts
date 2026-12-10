import { API_BASE, ApiProblem, http, saveBlob, type ISODate, type ISOInstant, type ProblemDetail, type UUID } from '@/shared/api';

/**
 * Reporting framework, statutory templates and the output file centre (EP-SAAS-07). Types restate the records of
 * `ReportService`, `ReportDefinition`, `StatutoryTemplates` and `OutputFileCentre` / `OutputFileProvider` 1:1.
 */

// ------------------------------------------------------------------------------------------------ report catalogue

export type ReportKind = 'REPORT' | 'LIST';
export type ParamType = 'TEXT' | 'DATE' | 'MONTH' | 'INTEGER' | 'BOOLEAN' | 'UUID' | 'ENUM';
export type ColumnType = 'TEXT' | 'INTEGER' | 'DECIMAL' | 'MONEY' | 'DATE' | 'DATETIME' | 'BOOLEAN';
export type Sensitivity = 'NONE' | 'PII' | 'PAY';
/** Core's field-mask level the preview was run with (`MaskLevel`). */
export type MaskLevel = 'NONE' | 'PII' | 'PII_AND_PAY';
export type ExportFormat = 'xlsx' | 'csv' | 'pdf';
export type ExportLang = 'vi' | 'en';

/** The framework replaces a masked PII / PAY value by this text (`Cells.MASKED`). */
export const MASKED_CELL = '••••';

export interface ReportSummary {
  code: string;
  module: string;
  kind: ReportKind;
  nameVi: string;
  nameEn: string;
  descriptionVi?: string | null;
  descriptionEn?: string | null;
  category?: string | null;
  dataSource?: string | null;
}

export interface ModuleReports {
  module: string;
  reports: ReportSummary[];
}

/** `defaultValue` uses the request syntax (e.g. `ACTIVE`, `2027-01`). */
export interface ReportParameter {
  name: string;
  type: ParamType;
  required: boolean;
  labelVi?: string | null;
  labelEn?: string | null;
  options: string[];
  defaultValue?: string | null;
}

export interface ReportColumn {
  key: string;
  labelVi?: string | null;
  labelEn?: string | null;
  type: ColumnType;
  sensitivity: Sensitivity;
}

export interface ReportForm {
  report: ReportSummary;
  parameters: ReportParameter[];
  columns: ReportColumn[];
  canExport: boolean;
}

/** First rows, already masked and formatted as in the files; `truncated` when more rows exist. */
export interface Preview {
  code: string;
  asOf?: ISODate | null;
  dataAsOf: ISOInstant;
  columns: ReportColumn[];
  rows: string[][];
  truncated: boolean;
  maskLevel: MaskLevel;
}

export type ParameterValues = Record<string, string | number | boolean>;

export interface ExportRequest {
  parameters: ParameterValues;
  format: ExportFormat;
  lang: ExportLang;
  /** Columns in order; empty = all. */
  columns: string[];
}

/** Largest preview the backend serves (`ReportService.MAX_PREVIEW`). */
export const PREVIEW_LIMIT = 200;

// ------------------------------------------------------------------------------------------- statutory templates

export interface TemplateField {
  key: string;
  labelVi?: string | null;
  labelEn?: string | null;
  section: 'HEADER' | 'ROW' | string;
  type: 'TEXT' | 'NUMBER' | 'DATE' | string;
  required: boolean;
  maxLength?: number | null;
  pattern?: string | null;
  target?: string | null;
}

export interface StatutoryTemplate {
  id: UUID;
  formCode: string;
  version: string;
  ownerModule: string;
  titleVi: string;
  titleEn?: string | null;
  outputFormat: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  fields: TemplateField[];
  hasXsd: boolean;
  xsd?: string | null;
  contentSha256?: string | null;
}

/** One problem of an XML file: the element or mapped field, its position when known and the message. */
export interface TemplateProblem {
  field?: string | null;
  row?: number | null;
  line?: number | null;
  column?: number | null;
  message: string;
}

/** `checked` false: the version in force has no XSD, nothing was validated. */
export interface Validation {
  checked: boolean;
  formCode: string;
  version?: string | null;
  problems: TemplateProblem[];
  valid?: boolean;
}

// ------------------------------------------------------------------------------------------------ output files

export type UploadTarget = 'BANK' | 'ETAX' | 'ACCOUNTING';

export interface OutputKind {
  code: string;
  module: string;
  nameVi: string;
  nameEn: string;
  category?: string | null;
  /** Downloading needs a step-up authenticated session (bank files). */
  stepUp: boolean;
  uploadTarget?: UploadTarget | string | null;
  /** Statutory form the XML is validated against before download; null when not a statutory XML. */
  formCode?: string | null;
}

export interface OutputFile {
  kind: string;
  id: UUID;
  legalEntityId?: UUID | null;
  title?: string | null;
  period?: ISODate | null;
  status?: string | null;
  generatedAt?: ISOInstant | null;
  uploadedAt?: ISOInstant | null;
  sha256?: string | null;
  rowCount?: number | null;
  reference?: string | null;
}

export type OutputEventAction = 'DOWNLOADED' | 'UPLOADED' | string;

export interface OutputEvent {
  action: OutputEventAction;
  at: ISOInstant;
  actorId?: UUID | null;
  fileName?: string | null;
  sha256?: string | null;
  templateVersion?: string | null;
  uploadedOn?: ISODate | null;
  uploadTarget?: string | null;
  reference?: string | null;
  stepUp: boolean;
}

export interface FileView {
  kind: OutputKind;
  file: OutputFile;
  downloads: number;
  lastDownloadedAt?: ISOInstant | null;
  uploadedOn?: ISODate | null;
  uploadReference?: string | null;
  history: OutputEvent[];
}

export interface OutputFileFilters {
  kind?: string[];
  legalEntityId?: UUID;
  from?: ISODate;
  to?: ISODate;
  limit?: number;
}

export interface UploadMark {
  uploadedOn: ISODate;
  reference?: string | null;
}

// ------------------------------------------------------------------------------------------------ calls

/** POSTs a raw XML body (the generic client only sends JSON) and maps a problem answer to {@link ApiProblem}. */
async function postXml<T>(path: string, params: Record<string, string>, file: Blob): Promise<T> {
  const response = await fetch(`${API_BASE}${path}?${new URLSearchParams(params).toString()}`, {
    method: 'POST',
    headers: { Accept: 'application/json, application/problem+json', 'Content-Type': 'application/xml' },
    body: file,
    credentials: 'same-origin',
  });
  if (!response.ok) {
    const parsed = (await response.json().catch(() => ({}))) as Partial<ProblemDetail>;
    throw new ApiProblem({ ...parsed, status: response.status, code: parsed.code ?? `http-${response.status}` } as ProblemDetail);
  }
  return (await response.json()) as T;
}

export const filesApi = {
  catalogue: (module?: string) => http.get<ModuleReports[]>('/saas/reports', { params: { module } }),
  form: (code: string) => http.get<ReportForm>(`/saas/reports/${encodeURIComponent(code)}`),
  preview: (code: string, parameters: ParameterValues, limit?: number) =>
    http.post<Preview>(`/saas/reports/${encodeURIComponent(code)}/preview`, { parameters, limit }),
  exportReport: async (code: string, body: ExportRequest) => {
    const { blob, fileName } = await http.download(`/saas/reports/${encodeURIComponent(code)}/export`, { method: 'POST', body });
    const name = fileName ?? `${code.replace(/\W+/g, '-')}.${body.format}`;
    saveBlob(blob, name);
    return name;
  },

  templates: (formCode?: string) => http.get<StatutoryTemplate[]>('/saas/statutory-templates', { params: { formCode } }),
  inForce: (formCode: string, period: ISODate) =>
    http.get<StatutoryTemplate>(`/saas/statutory-templates/${encodeURIComponent(formCode)}/in-force`, { params: { period } }),
  validate: (formCode: string, period: ISODate, xml: Blob) =>
    postXml<Validation>(`/saas/statutory-templates/${encodeURIComponent(formCode)}/validate`, { period }, xml),

  kinds: () => http.get<OutputKind[]>('/saas/output-files/kinds'),
  files: (f: OutputFileFilters) => http.get<FileView[]>('/saas/output-files', { params: { ...f } }),
  download: async (kind: string, id: UUID, fallback: string) => {
    const { blob, fileName } = await http.download(`/saas/output-files/${encodeURIComponent(kind)}/${id}/content`);
    const name = fileName ?? fallback;
    saveBlob(blob, name);
    return name;
  },
  markUploaded: (kind: string, id: UUID, body: UploadMark) =>
    http.post<FileView>(`/saas/output-files/${encodeURIComponent(kind)}/${id}/uploaded`, body),
};
