import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { fileForm } from '../../common';
import { profileApi, type CertificateData, type ChangeRequestBody, type EmergencyContactData } from './api';

export const profileKeys = {
  all: ['people', 'profile-p2'] as const,
  emergency: (personId: UUID) => ['people', 'profile-p2', personId, 'emergency'] as const,
  legacy: (personId: UUID) => ['people', 'profile-p2', personId, 'legacy'] as const,
  certificates: (personId: UUID) => ['people', 'profile-p2', personId, 'certificates'] as const,
  safety: (personId: UUID) => ['people', 'profile-p2', personId, 'safety'] as const,
  verifications: (personId: UUID) => ['people', 'profile-p2', personId, 'verifications'] as const,
  vneid: ['people', 'profile-p2', 'vneid'] as const,
  missing: ['people', 'profile-p2', 'missing'] as const,
  expiring: (days: number) => ['people', 'profile-p2', 'expiring', days] as const,
  myRequests: ['people', 'profile-p2', 'my-requests'] as const,
  myEmergency: ['people', 'profile-p2', 'my-emergency'] as const,
  requests: (status?: string) => ['people', 'profile-p2', 'requests', { status }] as const,
};

export const useEmergencyContacts = (personId: UUID) =>
  useQuery({ queryKey: profileKeys.emergency(personId), queryFn: () => profileApi.emergencyContacts(personId) });
export const useLegacyNotes = (personId: UUID, enabled: boolean) =>
  useQuery({ queryKey: profileKeys.legacy(personId), queryFn: () => profileApi.legacyNotes(personId), enabled });
export const useCertificates = (personId: UUID) =>
  useQuery({ queryKey: profileKeys.certificates(personId), queryFn: () => profileApi.certificates(personId) });
export const useSafetyTraining = (personId: UUID) =>
  useQuery({ queryKey: profileKeys.safety(personId), queryFn: () => profileApi.safetyTraining(personId) });
export const useVerifications = (personId: UUID) =>
  useQuery({ queryKey: profileKeys.verifications(personId), queryFn: () => profileApi.verifications(personId) });
export const useVneidCapabilities = () =>
  useQuery({ queryKey: profileKeys.vneid, queryFn: profileApi.verificationCapabilities, staleTime: 5 * 60_000 });
export const useMissingEmergencyContacts = () => useQuery({ queryKey: profileKeys.missing, queryFn: profileApi.missingEmergencyContacts });
export const useExpiringCertificates = (days: number) =>
  useQuery({ queryKey: profileKeys.expiring(days), queryFn: () => profileApi.expiringCertificates(days) });
export const useMyChangeRequests = () => useQuery({ queryKey: profileKeys.myRequests, queryFn: profileApi.myChangeRequests });
export const useMyEmergencyContacts = () => useQuery({ queryKey: profileKeys.myEmergency, queryFn: profileApi.myEmergencyContacts });
export const useChangeRequests = (status?: string) =>
  useQuery({ queryKey: profileKeys.requests(status), queryFn: () => profileApi.changeRequests(status) });

function useProfileMutation<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: profileKeys.all }) });
}

export const useSaveEmergencyContact = (personId: UUID) =>
  useProfileMutation((a: { id?: UUID; version?: number; contact: EmergencyContactData }) =>
    a.id ? profileApi.changeEmergencyContact(personId, a.id, a.version ?? 0, a.contact) : profileApi.addEmergencyContact(personId, a.contact),
  );
export const useRemoveEmergencyContact = (personId: UUID) => useProfileMutation((id: UUID) => profileApi.removeEmergencyContact(personId, id));
export const useConvertLegacy = (personId: UUID) =>
  useProfileMutation((a: { contactId: UUID; contact: EmergencyContactData }) => profileApi.convertLegacy(personId, a.contactId, a.contact));

export const useSaveCertificate = (personId: UUID) =>
  useProfileMutation((a: { id?: UUID; version?: number; certificate: CertificateData }) =>
    a.id ? profileApi.changeCertificate(personId, a.id, a.version ?? 0, a.certificate) : profileApi.addCertificate(personId, a.certificate),
  );
export const useRevokeCertificate = (personId: UUID) =>
  useProfileMutation((a: { id: UUID; version: number }) => profileApi.revokeCertificate(personId, a.id, a.version));
export const useVerify = (personId: UUID) =>
  useProfileMutation((a: { method: string; capturedData: string }) => profileApi.verify(personId, { ...a, context: 'HR' }));

export const useSubmitChangeRequest = () =>
  useProfileMutation(async (a: { body: ChangeRequestBody; evidence?: File | null }) => {
    const evidenceDocumentId = a.evidence ? (await profileApi.uploadEvidence(fileForm(a.evidence))).id : null;
    return profileApi.submitChangeRequest({ ...a.body, evidenceDocumentId });
  });
export const useCancelChangeRequest = () => useProfileMutation((id: UUID) => profileApi.cancelChangeRequest(id));
