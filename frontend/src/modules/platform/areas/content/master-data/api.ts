import { type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/** Global master-data releases, operator side (BR-SAAS-032, US-SAAS-014/015): `PlatformMasterDataController`. */

export type ReleaseStatus = 'DRAFT' | 'IN_REVIEW' | 'APPROVED' | 'PUBLISHED' | 'WITHDRAWN';
export const RELEASE_STATUSES: ReleaseStatus[] = ['DRAFT', 'IN_REVIEW', 'APPROVED', 'PUBLISHED', 'WITHDRAWN'];

/** `MasterDataReleaseService.Content`: the datasets of a release (rows mirror Core's master-data records). */
export interface ReleaseContent {
  countries: Record<string, unknown>[];
  adminUnits: Record<string, unknown>[];
  adminUnitMappings: Record<string, unknown>[];
  banks: Record<string, unknown>[];
  bankBranches: Record<string, unknown>[];
}

/** `MasterDataReleaseService.Draft`; `content` null keeps the draft's datasets. */
export interface ReleaseDraft {
  title: string;
  effectiveDate: ISODate;
  noticeVi?: string | null;
  noticeEn?: string | null;
  content?: ReleaseContent | null;
}

/** `MasterDataReleaseService.Issue`. */
export interface ReleaseIssue {
  dataset: string;
  key?: string | null;
  code: string;
  message: string;
}

/** `MasterDataReleaseService.DatasetDiff`. */
export interface DatasetDiff {
  dataset: string;
  added: string[];
  changed: Record<string, string[]>;
  unchanged: number;
}

/** `MasterDataReleaseService.ReleaseView`. */
export interface ReleaseView {
  id: UUID;
  releaseNo?: number | null;
  title: string;
  effectiveDate: ISODate;
  noticeVi?: string | null;
  noticeEn?: string | null;
  status: ReleaseStatus;
  createdBy: UUID;
  createdByName?: string | null;
  createdAt: ISOInstant;
  submittedAt?: ISOInstant | null;
  reviewedBy?: UUID | null;
  reviewedAt?: ISOInstant | null;
  reviewNote?: string | null;
  publishedBy?: UUID | null;
  publishedAt?: ISOInstant | null;
  contentSha256?: string | null;
  itemCounts?: Record<string, number> | null;
  lastError?: string | null;
  lastAttemptAt?: ISOInstant | null;
  content?: ReleaseContent | null;
}

const BASE = '/platform/master-data/releases';

export const masterDataApi = {
  list: (status?: string) => http.get<ReleaseView[]>(BASE, { params: { status } }),
  get: (id: UUID) => http.get<ReleaseView>(`${BASE}/${id}`),
  template: () => http.download(`${BASE}/template`),
  create: (body: ReleaseDraft) => http.post<ReleaseView>(BASE, body),
  update: (id: UUID, body: ReleaseDraft) => http.put<ReleaseView>(`${BASE}/${id}`, body),
  upload: (id: UUID, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return http.post<ReleaseView>(`${BASE}/${id}/upload`, form);
  },
  validation: (id: UUID) => http.get<ReleaseIssue[]>(`${BASE}/${id}/validation`),
  diff: (id: UUID) => http.get<DatasetDiff[]>(`${BASE}/${id}/diff`),
  submit: (id: UUID) => http.post<ReleaseView>(`${BASE}/${id}/submit`),
  approve: (id: UUID, note?: string) => http.post<ReleaseView>(`${BASE}/${id}/approve`, { note: note || null }),
  sendBack: (id: UUID, note: string) => http.post<ReleaseView>(`${BASE}/${id}/return`, { note }),
  publish: (id: UUID) => http.post<ReleaseView>(`${BASE}/${id}/publish`),
  withdraw: (id: UUID) => http.post<ReleaseView>(`${BASE}/${id}/withdraw`),
};
