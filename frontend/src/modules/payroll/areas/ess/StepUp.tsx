import type { CSSProperties } from 'react';
import { Alert, Button } from 'antd';
import { LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { reauthenticate } from '@/shared/auth';
import { ProblemAlert } from '@/shared/components';
import { PAY_ESS_NS } from './i18n';

/** Whether the server refused the action until the employee authenticates again with step-up (403). */
export function isStepUpRequired(error: unknown): boolean {
  return error instanceof ApiProblem && error.code === 'step-up-required';
}

/** The current page with `extra` search parameters merged in (e.g. the tab to reopen after the login). */
export function returnHere(extra: Record<string, string> = {}): string {
  const q = new URLSearchParams(window.location.search);
  Object.entries(extra).forEach(([k, v]) => q.set(k, v));
  const s = q.toString();
  return window.location.pathname + (s ? `?${s}` : '');
}

/** Leaves for a step-up login (ADR-0005, `acr=step-up`) and comes back to `returnTo` (default: this page). */
export function stepUp(returnTo: string = returnHere()) {
  reauthenticate(returnTo, { acr: 'step-up' });
}

/**
 * The error of a sensitive ESS action (payslip password, PIT finalisation authorisation, BR-PAY-102/104): a 403
 * `step-up-required` offers to sign in again with strong authentication and come back to `returnTo`; any other problem
 * is the usual alert.
 */
export function StepUpProblem({ error, returnTo, style }: { error: unknown; returnTo?: string; style?: CSSProperties }) {
  const { t } = useTranslation(PAY_ESS_NS);
  if (!error) return null;
  if (!isStepUpRequired(error)) return <ProblemAlert error={error} style={style} />;
  return (
    <Alert
      type="warning"
      showIcon
      icon={<LockOutlined />}
      style={style}
      message={t('stepUp.title')}
      description={t('stepUp.message')}
      action={
        <Button size="small" type="primary" onClick={() => stepUp(returnTo)}>
          {t('stepUp.action')}
        </Button>
      }
    />
  );
}
