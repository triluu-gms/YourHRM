import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { documentsApi, type CategoryRequest, type DownloadLink, type ESIGN_SEGMENTS, type LetterRequest, type SendForSignature } from './api';

export const documentKeys = {
  all: ['people', 'documents'] as const,
  categories: ['people', 'documents', 'categories'] as const,
  person: (personId: UUID) => ['people', 'documents', 'person', personId] as const,
  holds: (personId: UUID) => ['people', 'documents', 'person', personId, 'holds'] as const,
  envelopes: (personId: UUID) => ['people', 'documents', 'person', personId, 'envelopes'] as const,
  mine: ['people', 'documents', 'mine'] as const,
  retention: ['people', 'documents', 'retention'] as const,
  letters: (status?: string) => ['people', 'documents', 'letters', { status }] as const,
  myLetters: ['people', 'documents', 'my-letters'] as const,
  templates: ['people', 'documents', 'templates'] as const,
  esign: ['people', 'documents', 'esign-capabilities'] as const,
};

export function openLink(link: DownloadLink) {
  window.open(link.url, '_blank', 'noopener');
}

export const useCategories = () => useQuery({ queryKey: documentKeys.categories, queryFn: documentsApi.categories });
export const usePersonDocuments = (personId: UUID) =>
  useQuery({ queryKey: documentKeys.person(personId), queryFn: () => documentsApi.list(personId) });
export const useHolds = (personId: UUID) => useQuery({ queryKey: documentKeys.holds(personId), queryFn: () => documentsApi.holds(personId) });
export const useEnvelopes = (personId: UUID, enabled = true) =>
  useQuery({ queryKey: documentKeys.envelopes(personId), queryFn: () => documentsApi.envelopes(personId), enabled });
export const useMyEmployeeDocuments = () => useQuery({ queryKey: documentKeys.mine, queryFn: documentsApi.mine });
export const useESignCapabilities = (enabled = true) =>
  useQuery({ queryKey: documentKeys.esign, queryFn: documentsApi.esignCapabilities, enabled, staleTime: 5 * 60_000 });

export const useDocumentsDue = () => useQuery({ queryKey: [...documentKeys.retention, 'documents'], queryFn: documentsApi.documentsDue });
export const usePersonsDue = () => useQuery({ queryKey: [...documentKeys.retention, 'persons'], queryFn: documentsApi.personsDue });
export const usePurgeLog = () => useQuery({ queryKey: [...documentKeys.retention, 'log'], queryFn: documentsApi.purgeLog });

export const useLetters = (status?: string) =>
  useQuery({ queryKey: documentKeys.letters(status), queryFn: () => documentsApi.letters(status) });
export const useMyLetters = () => useQuery({ queryKey: documentKeys.myLetters, queryFn: documentsApi.myLetters });

export function useTemplates() {
  return useQuery({
    queryKey: documentKeys.templates,
    queryFn: async () => {
      const [definitions, templates] = await Promise.all([documentsApi.templateDefinitions(), documentsApi.templates()]);
      return {
        definitions: definitions.filter((d) => d.ownerModule === 'hr'),
        templates: templates.filter((t) => t.ownerModule === 'hr'),
      };
    },
  });
}

/** Mutation that invalidates every People documents query on success (lists are small). */
function useDocMutation<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: documentKeys.all }) });
}

export const useSaveCategory = () => useDocMutation((a: { code: string; body: CategoryRequest }) => documentsApi.saveCategory(a.code, a.body));
export const useUploadDocument = (personId: UUID) =>
  useDocMutation((a: { file: File; categoryCode: string; title?: string }) => documentsApi.upload(personId, a.file, a.categoryCode, a.title));
export const useAddDocumentVersion = () =>
  useDocMutation((a: { id: UUID; version: number; file: File }) => documentsApi.addVersion(a.id, a.version, a.file));
export const useWithdrawDocument = () => useDocMutation((a: { id: UUID; version: number }) => documentsApi.withdraw(a.id, a.version));
export const usePlaceHold = (personId: UUID) =>
  useDocMutation((a: { categoryCode?: string | null; reason: string; caseRef?: string | null }) => documentsApi.placeHold(personId, a));
export const useReleaseHold = () => useDocMutation((a: { id: UUID; reason: string }) => documentsApi.releaseHold(a.id, a.reason));
export const usePurgeDocuments = () => useDocMutation(() => documentsApi.purgeDocuments());
export const usePurgePersons = () => useDocMutation(() => documentsApi.purgePersons());
export const useVerifyLog = () => useMutation({ mutationFn: () => documentsApi.verifyLog() });

export const useSendForSignature = () =>
  useDocMutation((a: { subjectType: keyof typeof ESIGN_SEGMENTS; id: UUID; body: SendForSignature }) =>
    documentsApi.sendForSignature(a.subjectType, a.id, a.body),
  );
export const useEnvelopeAction = () =>
  useDocMutation((a: { id: UUID; action: 'refresh' | 'cancel' | 'national' }) =>
    a.action === 'refresh'
      ? documentsApi.refreshEnvelope(a.id)
      : a.action === 'cancel'
        ? documentsApi.cancelEnvelope(a.id)
        : documentsApi.registerNational(a.id),
  );

export const useRequestLetter = () => useDocMutation((body: LetterRequest) => documentsApi.requestLetter(body));
export const useCancelMyLetter = () => useDocMutation((id: UUID) => documentsApi.cancelMyLetter(id));
export const useIssueLetter = () => useDocMutation((body: LetterRequest) => documentsApi.issueLetter(body));
export const useRetryLetter = () => useDocMutation((id: UUID) => documentsApi.retryLetter(id));

export const useCreateTemplate = () => useDocMutation((code: string) => documentsApi.createTemplate(code));
export const useUploadTemplateVersion = () =>
  useDocMutation((a: { templateId: UUID; file: File; validFrom?: ISODate | null }) =>
    documentsApi.uploadTemplateVersion(a.templateId, a.file, a.validFrom),
  );
export const usePublishTemplateVersion = () =>
  useDocMutation((a: { templateId: UUID; versionId: UUID }) => documentsApi.publishTemplateVersion(a.templateId, a.versionId));

/** Opens a signed download link (≤ 15 min) fetched by `fetchLink`. */
export const useOpenLink = () => useMutation({ mutationFn: async (fetchLink: () => Promise<DownloadLink>) => openLink(await fetchLink()) });
