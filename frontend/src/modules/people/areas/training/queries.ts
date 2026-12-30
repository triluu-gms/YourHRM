import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { saveBlob, type ISODate, type UUID } from '@/shared/api';
import {
  trainingApi,
  type AttendanceLine,
  type BondInput,
  type CourseInput,
  type ResultLine,
  type SessionInput,
  type SessionStatus,
} from './api';

export const trainingKeys = {
  all: ['people', 'training'] as const,
  courses: ['people', 'training', 'courses'] as const,
  sessions: (status?: string) => ['people', 'training', 'sessions', { status }] as const,
  compliance: (asOf?: ISODate, status?: string) => ['people', 'training', 'compliance', { asOf, status }] as const,
  open: ['people', 'training', 'me', 'open'] as const,
  myEnrolments: ['people', 'training', 'me', 'enrolments'] as const,
  myBonds: ['people', 'training', 'me', 'bonds'] as const,
  allCourses: ['people', 'training', 'courses', 'all'] as const,
  session: (id: UUID) => ['people', 'training', 'session', id] as const,
  enrolments: (id: UUID) => ['people', 'training', 'session', id, 'enrolments'] as const,
  bonds: (status?: string) => ['people', 'training', 'bonds', { status }] as const,
};

export const useCourses = () => useQuery({ queryKey: trainingKeys.courses, queryFn: trainingApi.courses });
export const useSessions = (status?: string) =>
  useQuery({ queryKey: trainingKeys.sessions(status), queryFn: () => trainingApi.sessions(status) });
export const useCompliance = (asOf?: ISODate, status?: string) =>
  useQuery({ queryKey: trainingKeys.compliance(asOf, status), queryFn: () => trainingApi.compliance(asOf, status) });
export const useOpenSessions = () => useQuery({ queryKey: trainingKeys.open, queryFn: trainingApi.openForMe });
export const useMyEnrolments = () => useQuery({ queryKey: trainingKeys.myEnrolments, queryFn: trainingApi.myEnrolments });
export const useMyBonds = () => useQuery({ queryKey: trainingKeys.myBonds, queryFn: trainingApi.myBonds });
export const useAllCourses = () => useQuery({ queryKey: trainingKeys.allCourses, queryFn: trainingApi.allCourses });
export const useSession = (id: UUID) => useQuery({ queryKey: trainingKeys.session(id), queryFn: () => trainingApi.session(id) });
export const useEnrolments = (id: UUID) => useQuery({ queryKey: trainingKeys.enrolments(id), queryFn: () => trainingApi.enrolments(id) });
export const useBonds = (status?: string) => useQuery({ queryKey: trainingKeys.bonds(status), queryFn: () => trainingApi.bonds(status) });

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

function useTrainingMutation<V, R>(fn: (v: V) => Promise<R>) {
  const done = useInvalidate();
  return useMutation({ mutationFn: fn, onSuccess: done });
}

export const useSaveCourse = () =>
  useTrainingMutation((v: { id?: UUID; body: CourseInput }) => (v.id ? trainingApi.updateCourse(v.id, v.body) : trainingApi.createCourse(v.body)));
export const useUpdateSession = () => useTrainingMutation((v: { id: UUID; body: SessionInput }) => trainingApi.updateSession(v.id, v.body));
export const useNominate = () => useTrainingMutation((v: { id: UUID; employmentIds: UUID[] }) => trainingApi.nominate(v.id, v.employmentIds));
export const useWithdrawEnrolment = () => useTrainingMutation((enrolmentId: UUID) => trainingApi.withdrawEnrolment(enrolmentId));
export const useRecordAttendance = () => useTrainingMutation((v: { id: UUID; lines: AttendanceLine[] }) => trainingApi.attendance(v.id, v.lines));
export const useRecordResults = () => useTrainingMutation((v: { id: UUID; lines: ResultLine[] }) => trainingApi.results(v.id, v.lines));
export const useCompleteSession = () => useTrainingMutation((v: { id: UUID; version: number }) => trainingApi.complete(v.id, v.version));
export const useCreateBond = () => useTrainingMutation((body: BondInput) => trainingApi.createBond(body));
export const useSignBond = () =>
  useTrainingMutation((v: { id: UUID; signedDate: ISODate; version: number }) => trainingApi.signBond(v.id, v.signedDate, v.version));
export const useCancelBond = () => useTrainingMutation((v: { id: UUID; version: number }) => trainingApi.cancelBond(v.id, v.version));
export const useRequestRefund = () => useTrainingMutation((v: { id: UUID; version: number }) => trainingApi.requestRefund(v.id, v.version));
export const useWaiveBond = () =>
  useTrainingMutation((v: { id: UUID; reason: string; version: number }) => trainingApi.waiveBond(v.id, v.reason, v.version));
