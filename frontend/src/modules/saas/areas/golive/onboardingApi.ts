import { http, type ISOInstant, type UUID } from '@/shared/api';

/** Onboarding wizard (BR-SAAS-074): restates `OnboardingService.StepView` / `Progress`. */
export const ONBOARDING_STEPS = [
  'COMPANY',
  'ORG_STRUCTURE',
  'WORK_SCHEDULE',
  'LEAVE_POLICY',
  'PAY_CALENDAR',
  'EMPLOYEE_IMPORT',
  'USER_INVITES',
  'GO_LIVE',
] as const;
export type OnboardingStepCode = (typeof ONBOARDING_STEPS)[number];

export interface OnboardingStep {
  code: OnboardingStepCode;
  stepNo: number;
  /** DONE (from the module's data) | MANUAL_DONE | SKIPPED | TODO */
  status: 'DONE' | 'MANUAL_DONE' | 'SKIPPED' | 'TODO';
  count?: number | null;
  needed: number;
  /** False when no module reports on this step (module not bought): the admin marks it by hand. */
  signalAvailable: boolean;
  percent: number;
  path: string;
  note?: string | null;
  setBy?: UUID | null;
  setAt?: ISOInstant | null;
}

export interface OnboardingProgress {
  steps: OnboardingStep[];
  percent: number;
  done: number;
  total: number;
  nextStep?: OnboardingStepCode | null;
}

const O = '/saas/onboarding';

export const onboardingApi = {
  progress: () => http.get<OnboardingProgress>(O),
  done: (code: string, note?: string) => http.post<OnboardingProgress>(`${O}/steps/${code}/done`, { note: note ?? null }),
  skip: (code: string, note: string) => http.post<OnboardingProgress>(`${O}/steps/${code}/skip`, { note }),
  reopen: (code: string) => http.delete<OnboardingProgress>(`${O}/steps/${code}`),
};
