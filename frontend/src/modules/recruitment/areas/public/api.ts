import { API_BASE, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Public pages of Recruitment (P2C): the career site (BR-REC-014, NFR-REC-002/003) and the candidate portal
 * (BR-REC-034/046/048/059, NFR-REC-011). Neither has a user session, so both use plain `fetch` with their own error
 * type and never the app's 401 → login redirect.
 *
 * - Career site: `/recruitment/career-site/**` (`CareerSiteController`). The API wants the tenant's career-site service
 *   account (`rec.career_site.serve`, D-rec-dev1-14): the BFF / SSR host attaches it for anonymous visitors (the dev
 *   BFF: `YHRM_DEV_CAREER_SITE_TOKEN`). The browser never holds that token.
 * - Portal: `/recruitment/portal/**`: the signed link / session travels in the body only (never the URL), and every
 *   answer brings the next `session` (sliding 30-minute idle timeout).
 */
const CAREER = `${API_BASE}/recruitment/career-site`;
const PORTAL = `${API_BASE}/recruitment/portal`;

/** A failed public call with the backend problem code (`captcha-failed`, `portal-session-expired`…). */
export class PublicApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly detail?: string,
  ) {
    super(detail ?? code);
  }
}

async function call<T>(url: string, init: RequestInit = {}, credentials: RequestCredentials = 'same-origin'): Promise<T> {
  const response = await fetch(url, { ...init, credentials });
  if (!response.ok) {
    let code = 'generic';
    let detail: string | undefined;
    try {
      const p = (await response.json()) as { code?: string; detail?: string };
      code = p.code ?? code;
      detail = p.detail;
    } catch {
      // not a problem body
    }
    throw new PublicApiError(response.status, code, detail);
  }
  return (await response.json()) as T;
}

const post = (body: unknown): RequestInit => ({
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

// ------------------------------------------------------------------------------------------------ career site

/** `CareerSiteService.JobSummary`. */
export interface JobSummary {
  id: UUID;
  code: string;
  titleVi: string;
  titleEn?: string | null;
  orgUnitId?: UUID | null;
  orgUnitName?: string | null;
  locationId?: UUID | null;
  locationName?: string | null;
  jobLevelCode?: string | null;
  employmentType?: string | null;
  salaryText?: string | null;
  vacancies: number;
  postedAt?: ISOInstant | null;
  validThrough?: ISOInstant | null;
}

/** `CareerSiteService.PublicQuestion` (no knock-out answer). */
export interface PublicQuestion {
  code: string;
  type: 'YES_NO' | 'CHOICE' | 'NUMBER' | 'TEXT' | string;
  textVi: string;
  textEn?: string | null;
  options?: string[] | null;
  required?: boolean;
}

/** `CareerSiteService.JobDetail`; `jsonLd` is the schema.org `JobPosting` (NFR-REC-002 SEO). */
export interface JobDetail {
  job: JobSummary;
  jdVi?: string | null;
  jdEn?: string | null;
  requirements?: string | null;
  screeningQuestions: PublicQuestion[];
  jsonLd?: Record<string, unknown> | null;
}

/** `CareerSiteService.ConsentNotice`: the registry's notice in effect (BR-REC-059). */
export interface ConsentNotice {
  purpose: 'APPLICATION_PROCESSING' | 'TALENT_POOL' | string;
  version: number;
  titleVi: string;
  titleEn?: string | null;
  bodyVi: string;
  bodyEn?: string | null;
}

/** `CareerSiteService.ApplyForm`. */
export interface ApplyForm {
  familyName?: string | null;
  givenName?: string | null;
  fullName: string;
  email?: string | null;
  phone?: string | null;
  screeningAnswers: { code: string; answer: unknown }[];
  consent: boolean;
  consentNoticeVersion: string;
  captchaToken: string | null;
  talentPoolConsent?: boolean;
  talentPoolNoticeVersion?: string | null;
}

export interface ApplyResult {
  applicationId: UUID;
  duplicate: boolean;
}

export interface JobFilter {
  q?: string;
  jobLevel?: string;
}

export const careerApi = {
  jobs: (f: JobFilter = {}) => {
    const q = new URLSearchParams();
    if (f.q) q.set('q', f.q);
    if (f.jobLevel) q.set('jobLevel', f.jobLevel);
    q.set('limit', '200');
    return call<JobSummary[]>(`${CAREER}/jobs?${q.toString()}`);
  },
  job: (id: UUID) => call<JobDetail>(`${CAREER}/jobs/${id}`),
  notices: () => call<ConsentNotice[]>(`${CAREER}/consent-notices`),
  apply: (id: UUID, form: ApplyForm, cv: File | null) => {
    const body = new FormData();
    body.append('application', new Blob([JSON.stringify(form)], { type: 'application/json' }));
    if (cv) body.append('cv', cv);
    return call<ApplyResult>(`${CAREER}/jobs/${id}/apply`, { method: 'POST', body });
  },
};

/** CV rules of the apply form (NFR-REC-003): 10 MB, PDF / DOC / DOCX / JPG / PNG (the server checks again). */
export const CV_MAX_BYTES = 10 * 1024 * 1024;
export const CV_ACCEPT = '.pdf,.doc,.docx,.jpg,.jpeg,.png';

// ------------------------------------------------------------------------------------------------ candidate portal

/** `CandidatePortalService.PortalItem`. */
export interface PortalItem {
  code: string;
  nameVi: string;
  nameEn?: string | null;
  valueKind: string;
  requiresDocument: boolean;
  mandatory: boolean;
  hasValue: boolean;
  valueLast4?: string | null;
  hasDocument: boolean;
  status: string;
  rejectionReason?: string | null;
}

/** `CandidatePortalService.PortalView`; `purpose` = the link's purpose (PREBOARDING, INTERVIEW, OFFER, PRIVACY). */
export interface PortalSession {
  session: string;
  purpose: 'PREBOARDING' | 'INTERVIEW' | 'OFFER' | 'PRIVACY' | string;
  preboardingStatus?: string | null;
  items: PortalItem[];
}

/** `PortalScanService.PortalScanView`. */
export interface PortalScanView {
  session: string;
  itemCode: string;
  itemStatus: string;
  maxFiles: number;
  maxBytes: number;
  mediaTypes: string[];
}

/** `InterviewService.PortalInterview`. */
export interface PortalInterview {
  id: UUID;
  openingTitle?: string | null;
  roundNo: number;
  interviewType: string;
  status: string;
  scheduledStartAt?: ISOInstant | null;
  scheduledEndAt?: ISOInstant | null;
  locationText?: string | null;
  meetingUrl?: string | null;
  proposedSlots: { start: ISOInstant; end: ISOInstant }[];
}

/** `OfferService.PortalOffer`. */
export interface PortalOffer {
  id: UUID;
  offerVersion: number;
  status: string;
  openingTitle?: string | null;
  startDate: ISODate;
  employmentType?: string | null;
  contractTypeCode?: string | null;
  contractTermMonths?: number | null;
  probationDays?: number | null;
  salaryBasis: string;
  baseSalaryAmount?: number | null;
  agreedNetAmount?: number | null;
  currencyCode: string;
  allowances: { componentCode: string; amount: number; frequency?: string | null }[];
  benefits: string[];
  expiresOn?: ISODate | null;
  offerLetterDocumentId?: UUID | null;
  sentAt?: ISOInstant | null;
  respondedAt?: ISOInstant | null;
  responseChannel?: string | null;
}

/** `PortalConsentService.PortalConsent`. */
export interface PortalConsent {
  purpose: string;
  noticeVersion?: number | null;
  titleVi?: string | null;
  titleEn?: string | null;
  bodyVi?: string | null;
  bodyEn?: string | null;
  consented: boolean;
}

export type OfferResponse = 'ACCEPT' | 'DECLINE' | 'REQUEST_CHANGE';

/** The portal never sends cookies (`credentials: 'omit'`): the link in the body is the only credential. */
const portal = <T>(path: string, body: unknown) => call<T>(`${PORTAL}${path}`, post(body), 'omit');

export const portalApi = {
  open: (token: string) => portal<PortalSession>('/session', { token }),
  submitItem: (token: string, code: string, value: string) =>
    portal<PortalSession>(`/preboarding/items/${encodeURIComponent(code)}`, { token, value }),
  uploadScan: (token: string, code: string, file: File) => {
    const body = new FormData();
    body.append('token', token);
    body.append('file', file);
    return call<PortalScanView>(`${PORTAL}/preboarding/items/${encodeURIComponent(code)}/scans`, { method: 'POST', body }, 'omit');
  },
  interviews: (token: string) => portal<{ session: string; interviews: PortalInterview[] }>('/interviews', { token }),
  selectSlot: (token: string, id: UUID, start: ISOInstant) =>
    portal<{ session: string; interview: PortalInterview }>(`/interviews/${id}/select-slot`, { token, start }),
  offer: (token: string) => portal<{ session: string; offer: PortalOffer | null }>('/offers', { token }),
  respond: (token: string, id: UUID, response: OfferResponse, declineReasonCode?: string | null, comment?: string | null) =>
    portal<{ session: string; offer: PortalOffer | null }>(`/offers/${id}/response`, {
      token,
      response,
      declineReasonCode: declineReasonCode ?? null,
      comment: comment ?? null,
    }),
  consents: (token: string) => portal<{ session: string; consents: PortalConsent[] }>('/consents', { token }),
  decide: (token: string, purpose: string, consent: boolean, noticeVersion?: number | null) =>
    portal<{ session: string; consents: PortalConsent[] }>(`/consents/${purpose}`, {
      token,
      consent,
      noticeVersion: noticeVersion ?? null,
    }),
};

/** Problem codes that mean "open the link again" (NFR-REC-011). */
export const PORTAL_SESSION_GONE = ['portal-link-invalid', 'portal-session-expired'];
