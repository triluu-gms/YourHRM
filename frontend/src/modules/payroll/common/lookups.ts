import { useQuery } from '@tanstack/react-query';
import { http, type UUID } from '@/shared/api';

/**
 * Read-only Core lookups used by Payroll screens. Payroll may not import other modules (eslint boundaries), so the
 * minimal shape of the endpoint is restated here.
 */
export interface LegalEntityLookup {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; legalNameEn?: string | null; shortName?: string | null } | null;
}

export const useLegalEntities = () =>
  useQuery({
    queryKey: ['pay', 'lookup', 'legal-entities'] as const,
    queryFn: () => http.get<LegalEntityLookup[]>('/core/legal-entities'),
    staleTime: 10 * 60_000,
  });

export function legalEntityLabel(le: LegalEntityLookup | undefined, language: string): string {
  if (!le) return '';
  const c = le.current;
  const name =
    c?.shortName ||
    (language.startsWith('en') ? c?.legalNameEn || c?.legalNameVi : c?.legalNameVi || c?.legalNameEn);
  return name ? `${le.code} – ${name}` : le.code;
}
