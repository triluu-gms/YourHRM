import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { saveBlob, type ISODate, type UUID } from '@/shared/api';
import { trainingApi, type SessionInput, type SessionStatus } from './api';

export const trainingKeys = {
  all: ['people', 'training'] as const,
  courses: ['people', 'training', 'courses'] as const,
  sessions: (status?: string) => ['people', 'training', 'sessions', { status }] as const,
  compliance: (asOf?: ISODate, status?: string) => ['people', 'training', 'compliance', { asOf, status }] as const,
  open: ['people', 'training', 'me', 'open'] as const,
  myEnrolments: ['people', 'training', 'me', 'enrolments'] as const,
  myBonds: ['people', 'training', 'me', 'bonds'] as const,
};

export const useCourses = () => useQuery({ queryKey: trainingKeys.courses, queryFn: trainingApi.courses });
export const useSessions = (status?: string) =>
  useQuery({ queryKey: trainingKeys.sessions(status), queryFn: () => trainingApi.sessions(status) });
export const useCompliance = (asOf?: ISODate, status?: string) =>
  useQuery({ queryKey: trainingKeys.compliance(asOf, status), queryFn: () => trainingApi.compliance(asOf, status) });
export const useOpenSessions = () => useQuery({ queryKey: trainingKeys.open, queryFn: trainingApi.openForMe });
export const useMyEnrolments = () => useQuery({ queryKey: trainingKeys.myEnrolments, queryFn: trainingApi.myEnrolments });
export const useMyBonds = () => useQuery({ queryKey: trainingKeys.myBonds, queryFn: trainingApi.myBonds });

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: trainingKeys.all });
}

export function useCreateSession() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: SessionInput) => trainingApi.createSession(body), onSuccess: done });
}

export function useSetSessionStatus() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: (v: { id: UUID; status: SessionStatus; version: number }) => trainingApi.setStatus(v.id, v.status, v.version),
    onSuccess: done,
  });
}

export function useEnrol() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { sessionId: UUID; note?: string }) => trainingApi.enrol(v.sessionId, v.note), onSuccess: done });
}

export function useWithdraw() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (enrolmentId: UUID) => trainingApi.withdraw(enrolmentId), onSuccess: done });
}

export function useExportCompliance() {
  return useMutation({
    mutationFn: async (v: { asOf?: ISODate; status?: string }) => {
      const { blob, fileName } = await trainingApi.complianceExport(v.asOf, v.status);
      saveBlob(blob, fileName ?? 'training-compliance.csv');
    },
  });
}
