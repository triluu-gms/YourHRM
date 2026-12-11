import { http, saveBlob, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/*
 * The import engine (BR-CORE-110..112/114, US-CORE-110..117). Types mirror `ImportService`'s records and the endpoints
 * of `ImportController` (`/core/imports`). Every import type declares its own permission, which the backend checks
 * on every call: `types` lists only the types the caller may run, and a job of another type is not found.
 *
 * Lifecycle: UPLOADED → (antivirus scan) PARSING → PARSED → VALIDATING → VALIDATED (dry-run done) → COMMITTING →
 * COMMITTED → ROLLED_BACK (≤ 24 h). Opening-balance jobs stop at RECONCILED, are signed off (SIGNED_OFF) and only then
 * committed. FAILED / CANCELLED / PURGED are final.
 */

export type ColumnType = 'TEXT' | 'INTEGER' | 'DECIMAL' | 'DATE' | 'BOOLEAN' | 'CODE';

/** `ImportType.Column`: one template column. Sensitive columns never appear in the preview grid. */
export interface ImportColumn {
  key: string;
  headerVi: string;
  headerEn: string;
  type: ColumnType;
  required: boolean;
  lookup?: string | null;
  sensitive: boolean;
  hintVi?: string | null;
  hintEn?: string | null;
}

/** `ImportType.ControlCheck`: a reconciliation check of an opening-balance import. */
export interface ControlCheck {
  code: string;
  labelVi: string;
  labelEn: string;
}

/** `ImportService.ImportTypeView`. */
export interface ImportTypeView {
  code: string;
  ownerModule: string;
  nameVi: string;
  nameEn: string;
  templateVersion: string;
  /** Rows without errors may be committed while other rows have errors. */
  partialCommit: boolean;
  /** Has the OPENING_BALANCE mode (reconciliation + sign-off before commit). */
  openingBalance: boolean;
  /** Import types whose opening-balance job must be committed first. */
  dependsOn: string[];
  columns: ImportColumn[];
  businessKey: string[];
  controlChecks: ControlCheck[];
}

export type ImportMode = 'STANDARD' | 'OPENING_BALANCE';

export type JobStatus =
  | 'UPLOADED'
  | 'PARSING'
  | 'PARSED'
  | 'VALIDATING'
  | 'VALIDATED'
  | 'RECONCILED'
  | 'SIGNED_OFF'
  | 'COMMITTING'
  | 'COMMITTED'
  | 'FAILED'
  | 'ROLLED_BACK'
  | 'CANCELLED'
  | 'PURGED';

/** Statuses during which a worker is busy: the page polls the job. */
export const RUNNING_STATUSES: readonly JobStatus[] = ['UPLOADED', 'PARSING', 'PARSED', 'VALIDATING', 'COMMITTING'];
/** Statuses of an opening-balance job that has been reconciled: its reconciliation report can be downloaded. */
export const RECONCILED_STATUSES: readonly JobStatus[] = ['RECONCILED', 'SIGNED_OFF', 'COMMITTING', 'COMMITTED', 'ROLLED_BACK'];
/** Statuses from which the job can be cancelled. */
export const CANCELLABLE_STATUSES: readonly JobStatus[] = [
  'UPLOADED',
  'PARSING',
  'PARSED',
  'VALIDATING',
  'VALIDATED',
  'RECONCILED',
  'SIGNED_OFF',
  'FAILED',
];
export const ALL_STATUSES: readonly JobStatus[] = [
  'UPLOADED',
  'PARSING',
  'PARSED',
  'VALIDATING',
  'VALIDATED',
  'RECONCILED',
  'SIGNED_OFF',
  'COMMITTING',
  'COMMITTED',
  'FAILED',
  'ROLLED_BACK',
  'CANCELLED',
  'PURGED',
];

export type ReconciliationStatus = 'MATCHED' | 'MISMATCH' | 'WAIVED';

/** `ImportService.ReconciliationView`. */
export interface ReconciliationLine {
  id: UUID;
  checkCode: string;
  grainKey: string;
  controlValue?: number | null;
  stagedValue?: number | null;
  committedValue?: number | null;
  tolerance?: number | null;
  status: ReconciliationStatus;
  waiverReason?: string | null;
}

/** `ImportService.JobView`. */
export interface ImportJob {
  id: UUID;
  importType: string;
  ownerModule: string;
  mode: ImportMode;
  status: JobStatus;
  legalEntityId?: UUID | null;
  asOfDate?: ISODate | null;
  fileDocumentId?: UUID | null;
  fileSha256?: string | null;
  rowCount: number;
  errorCount: number;
  warningCount: number;
  processedCount: number;
  failureReason?: string | null;
  dependsOnJobId?: UUID | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
  committedAt?: ISOInstant | null;
  rollbackUntil?: ISOInstant | null;
  rolledBackAt?: ISOInstant | null;
  signedOffBy?: UUID | null;
  signedOffAt?: ISOInstant | null;
  reconciliation: ReconciliationLine[];
}

export type RowStatus = 'PARSED' | 'VALID' | 'WARNING' | 'ERROR' | 'COMMITTED' | 'SKIPPED';

/** `ImportType.RowMessage` as stored on a row. */
export interface RowMessage {
  field?: string | null;
  code: string;
  severity: 'ERROR' | 'WARNING';
  messageVi: string;
  messageEn: string;
}

/** `ImportService.RowView`: one staged row (preview without sensitive columns). */
export interface ImportRow {
  rowNo: number;
  status: RowStatus;
  businessKey?: string | null;
  preview?: Record<string, unknown> | null;
  messages?: RowMessage[] | null;
  targetEntity?: string | null;
  targetId?: UUID | null;
  commitAction?: 'CREATED' | 'UPDATED' | null;
}

export interface JobListParams {
  importType?: string;
  status?: JobStatus;
  from?: ISOInstant;
  to?: ISOInstant;
}

export interface UploadRequest {
  file: File;
  importType: string;
  mode: ImportMode;
  legalEntityId?: UUID | null;
  asOfDate?: ISODate | null;
}

export type FileLanguage = 'vi' | 'en';

async function download(path: string, lang: FileLanguage, fallbackName: string) {
  const { blob, fileName } = await http.download(path, { params: { lang } });
  saveBlob(blob, fileName ?? fallbackName);
}

export const importsApi = {
  types: () => http.get<ImportTypeView[]>('/core/imports/types'),
  jobs: (params: JobListParams) => http.get<ImportJob[]>('/core/imports/jobs', { params: { ...params } }),
  job: (id: UUID) => http.get<ImportJob>(`/core/imports/jobs/${id}`),
  rows: (id: UUID, params: { status?: RowStatus; page: number; size: number }) =>
    http.get<ImportRow[]>(`/core/imports/jobs/${id}/rows`, { params: { ...params } }),
  upload: (r: UploadRequest) => {
    const form = new FormData();
    form.append('file', r.file);
    return http.post<ImportJob>('/core/imports/jobs', form, {
      params: { importType: r.importType, mode: r.mode, legalEntityId: r.legalEntityId, asOfDate: r.asOfDate },
    });
  },
  commit: (id: UUID) => http.post<ImportJob>(`/core/imports/jobs/${id}/commit`),
  cancel: (id: UUID) => http.post<ImportJob>(`/core/imports/jobs/${id}/cancel`),
  rollback: (id: UUID) => http.post<ImportJob>(`/core/imports/jobs/${id}/rollback`),
  waive: (id: UUID, reconciliationId: UUID, reason: string) =>
    http.post<ImportJob>(`/core/imports/jobs/${id}/reconciliation/${reconciliationId}/waive`, { reason }),
  signOff: (id: UUID) => http.post<ImportJob>(`/core/imports/jobs/${id}/sign-off`),

  downloadTemplate: (code: string, lang: FileLanguage) =>
    download(`/core/imports/types/${code}/template`, lang, `${code}-template.xlsx`),
  downloadErrorFile: (id: UUID, lang: FileLanguage) =>
    download(`/core/imports/jobs/${id}/error-file`, lang, `import-${id}-errors.xlsx`),
  downloadReconciliation: (id: UUID, lang: FileLanguage) =>
    download(`/core/imports/jobs/${id}/reconciliation-report`, lang, `import-${id}-reconciliation.xlsx`),
};

/** The name of an import type in the UI language; the code when the type is unknown (another module, no access). */
export function typeName(types: ImportTypeView[] | undefined, code: string, language: string): string {
  const type = types?.find((t) => t.code === code);
  if (!type) return code;
  return language.startsWith('en') ? type.nameEn || type.nameVi : type.nameVi || type.nameEn;
}

export function fileLanguage(language: string): FileLanguage {
  return language.startsWith('en') ? 'en' : 'vi';
}

/** A committed job can be rolled back until `rollbackUntil` (24 h after its commit). */
export function canRollback(job: ImportJob, now: Date = new Date()): boolean {
  return job.status === 'COMMITTED' && !!job.rollbackUntil && new Date(job.rollbackUntil).getTime() > now.getTime();
}

/** Commit is the next step of a validated STANDARD job and of a signed-off OPENING_BALANCE job. */
export function canCommit(job: ImportJob, type?: ImportTypeView): boolean {
  const ready = job.mode === 'OPENING_BALANCE' ? job.status === 'SIGNED_OFF' : job.status === 'VALIDATED';
  if (!ready) return false;
  return job.errorCount === 0 || !!type?.partialCommit;
}
