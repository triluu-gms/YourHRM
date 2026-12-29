import { http, type ISOInstant, type UUID } from '@/shared/api';
import type { FormLayout } from '@/shared/components';

/* No-code form customisation (BR-SAAS-028). */

export interface LayoutVersion {
  formKey: string;
  version: number;
  status: 'DRAFT' | 'PUBLISHED' | 'SUPERSEDED';
  layout: FormLayout;
  note?: string | null;
  revertedFrom?: number | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
}

export interface FormView {
  formKey: string;
  published?: LayoutVersion | null;
  draft?: LayoutVersion | null;
  versions: LayoutVersion[];
}

export interface FormSummary {
  formKey: string;
  published?: number | null;
  draft?: number | null;
  versions: number;
  lastChange: ISOInstant;
}

const base = (formKey: string) => `/saas/form-layouts/${formKey}`;

export const formLayoutApi = {
  forms: () => http.get<FormSummary[]>('/saas/form-layouts'),
  form: (formKey: string) => http.get<FormView>(base(formKey)),
  saveDraft: (formKey: string, layout: FormLayout, note?: string | null) =>
    http.put<FormView>(`${base(formKey)}/draft`, { layout, note }),
  discardDraft: (formKey: string) => http.delete<FormView>(`${base(formKey)}/draft`),
  publish: (formKey: string) => http.post<FormView>(`${base(formKey)}/draft/publish`),
  revert: (formKey: string, version: number, note?: string | null) =>
    http.post<FormView>(`${base(formKey)}/versions/${version}/revert`, { note }),
  reset: (formKey: string) => http.post<FormView>(`${base(formKey)}/reset`),
};
