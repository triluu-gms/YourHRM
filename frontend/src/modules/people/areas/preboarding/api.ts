import { API_BASE, http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

export type InvitationStatus = 'PREPARED' | 'OPEN' | 'SUBMITTED' | 'COMPLETED' | 'EXPIRED' | 'CANCELLED';
export const INVITATION_STATUSES: InvitationStatus[] = ['PREPARED', 'OPEN', 'SUBMITTED', 'COMPLETED', 'EXPIRED', 'CANCELLED'];
export type ItemStatus = 'PENDING' | 'SUBMITTED' | 'VERIFIED' | 'REJECTED' | 'WAIVED';
export type ItemKind = 'TEXT' | 'SENSITIVE' | 'DOCUMENT' | 'CONSENT';

/** `PreHireService.ItemView`. */
export interface ItemView {
  id: UUID;
  code: string;
  kind: ItemKind;
  mandatory: boolean;
  nameVi: string;
  nameEn: string;
  valueText?: string | null;
  valueLast4?: string | null;
  hasValue: boolean;
  documentId?: UUID | null;
  status: ItemStatus;
  rejectionReason?: string | null;
  version: number;
}

/** `PreHireService.InvitationView`. */
export interface InvitationView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  hireDate: ISODate;
  status: InvitationStatus;
  expiresAt?: ISOInstant | null;
  mandatoryItems: number;
  settledMandatoryItems: number;
  items: ItemView[];
  version: number;
}

export interface IssuedLink {
  invitation: InvitationView;
  token: string;
  portalPath: string;
}

export const preboardingApi = {
  list: (status?: InvitationStatus) => http.get<InvitationView[]>('/people/preboarding', { params: { status } }),
  get: (employmentId: UUID) => http.get<InvitationView>(`/people/employments/${employmentId}/preboarding`),
  link: (employmentId: UUID) => http.post<IssuedLink>(`/people/employments/${employmentId}/preboarding/link`, {}),
  review: (itemId: UUID, action: 'verify' | 'reject' | 'waive', version: number, reason?: string) =>
    http.post<InvitationView>(`/people/preboarding-items/${itemId}/${action}`, { version, reason: reason ?? null }),
};

// ------------------------------------------------------------------------------------------------ public portal

/** `PreboardingPortalService.PortalItem`. */
export interface PortalItem {
  code: string;
  kind: ItemKind;
  mandatory: boolean;
  nameVi: string;
  nameEn: string;
  value?: string | null;
  valueLast4?: string | null;
  hasDocument: boolean;
  status: ItemStatus;
  rejectionReason?: string | null;
  editable: boolean;
}

/** `PreboardingPortalService.PortalView`; `session` replaces the token for the next call. */
export interface PortalView {
  session: string;
  employeeName: string;
  hireDate: ISODate;
  status: InvitationStatus;
  expiresAt?: ISOInstant | null;
  items: PortalItem[];
}

/** Portal error with the backend problem code (no session: plain fetch, never the app's login redirect). */
export class PortalError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}

async function call(path: string, init: RequestInit): Promise<PortalView> {
  const response = await fetch(`${API_BASE}/people/preboarding-portal${path}`, { ...init, credentials: 'omit' });
  if (!response.ok) {
    let code = 'generic';
    try {
      code = ((await response.json()) as { code?: string }).code ?? code;
    } catch {
      // not a problem body
    }
    throw new PortalError(response.status, code);
  }
  return (await response.json()) as PortalView;
}

const json = (body: unknown): RequestInit => ({
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

/** The token travels in the body only (never in the URL). */
export const portalApi = {
  open: (token: string) => call('/session', json({ token })),
  value: (token: string, code: string, value?: string, consent?: boolean) =>
    call(`/items/${code}`, json({ token, value: value ?? null, consent: consent ?? null })),
  document: (token: string, code: string, file: File) => {
    const form = new FormData();
    form.append('token', token);
    form.append('file', file);
    return call(`/items/${code}/document`, { method: 'POST', body: form });
  },
  submit: (token: string) => call('/submit', json({ token })),
};
