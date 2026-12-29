import { API_BASE, ApiProblem, http, type ISOInstant, type ProblemDetail } from '@/shared/api';

/* White-label (BR-SAAS-029) and custom domain (BR-SAAS-030). */

export type AddOnAccess = 'ENABLED' | 'READ_ONLY' | 'NONE';

export interface EffectiveBranding {
  productName?: string | null;
  primaryColor?: string | null;
  /** sha256 of the logo, null without one: also the cache key of the logo URL. */
  logoVersion?: string | null;
}

export interface DnsRecord {
  type: 'TXT' | 'CNAME';
  name: string;
  value: string;
  found: boolean;
}

export interface BrandingView {
  productName?: string | null;
  primaryColor?: string | null;
  hasLogo: boolean;
  logoVersion?: string | null;
  version: number;
  updatedAt: ISOInstant;
}

export interface SenderDomainView {
  domain: string;
  localPart: string;
  fromAddress: string;
  status: 'PENDING' | 'VERIFIED' | 'FAILED';
  lastCheckedAt?: ISOInstant | null;
  lastError?: string | null;
  verifiedAt?: ISOInstant | null;
  records: DnsRecord[];
}

export interface CustomDomainView {
  hostname: string;
  status: 'PENDING' | 'VERIFIED' | 'ACTIVE' | 'FAILED';
  certStatus: 'NONE' | 'PENDING' | 'ISSUED' | 'EXPIRING' | 'FAILED';
  certExpiresAt?: ISOInstant | null;
  lastCheckedAt?: ISOInstant | null;
  lastError?: string | null;
  verifiedAt?: ISOInstant | null;
  activatedAt?: ISOInstant | null;
  url: string;
  records: DnsRecord[];
}

export interface WhiteLabelSettings {
  whiteLabel: AddOnAccess;
  customDomain: AddOnAccess;
  defaultHost?: string | null;
  branding?: BrandingView | null;
  senderDomain?: SenderDomainView | null;
  customDomainSettings?: CustomDomainView | null;
}

export const LOGO_TYPES = ['image/png', 'image/jpeg', 'image/webp'];
export const MAX_LOGO_BYTES = 262_144;

export const logoUrl = (version: string) => `${API_BASE}/saas/branding/logo?v=${version}`;

/** The logo is sent as the raw image (the server recognises the type from the bytes). */
async function uploadLogo(file: File): Promise<WhiteLabelSettings> {
  const response = await fetch(`${API_BASE}/saas/white-label/branding/logo`, {
    method: 'PUT',
    headers: { 'Content-Type': file.type || 'application/octet-stream', Accept: 'application/json, application/problem+json' },
    body: file,
    credentials: 'same-origin',
  });
  if (!response.ok) {
    let problem: ProblemDetail;
    try {
      problem = { status: response.status, code: `http-${response.status}`, ...(await response.json()) } as ProblemDetail;
    } catch {
      problem = { status: response.status, code: `http-${response.status}`, title: response.statusText };
    }
    throw new ApiProblem(problem);
  }
  return (await response.json()) as WhiteLabelSettings;
}

export const whiteLabelApi = {
  branding: () => http.get<EffectiveBranding>('/saas/branding'),
  settings: () => http.get<WhiteLabelSettings>('/saas/white-label'),
  saveBranding: (body: { productName?: string | null; primaryColor?: string | null }) =>
    http.put<WhiteLabelSettings>('/saas/white-label/branding', body),
  uploadLogo,
  removeLogo: () => http.delete<WhiteLabelSettings>('/saas/white-label/branding/logo'),
  resetBranding: () => http.delete<WhiteLabelSettings>('/saas/white-label/branding'),
  setSenderDomain: (body: { domain: string; localPart?: string | null }) =>
    http.put<WhiteLabelSettings>('/saas/white-label/sender-domain', body),
  checkSenderDomain: () => http.post<WhiteLabelSettings>('/saas/white-label/sender-domain/check'),
  removeSenderDomain: () => http.delete<WhiteLabelSettings>('/saas/white-label/sender-domain'),
  setCustomDomain: (body: { hostname: string }) => http.put<WhiteLabelSettings>('/saas/white-label/custom-domain', body),
  checkCustomDomain: () => http.post<WhiteLabelSettings>('/saas/white-label/custom-domain/check'),
  removeCustomDomain: () => http.delete<WhiteLabelSettings>('/saas/white-label/custom-domain'),
};
