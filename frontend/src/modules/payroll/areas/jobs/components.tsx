import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { JobOutcome, JobTrigger } from './api';
import { JOBS_NS } from './i18n';

export const NS = JOBS_NS;

const OUTCOME_COLOURS: Record<JobOutcome, string> = { OK: 'green', INCIDENTS: 'orange', FAILED: 'red' };

export function OutcomeTag({ outcome }: { outcome: JobOutcome }) {
  const { t } = useTranslation(NS);
  return (
    <Tag color={OUTCOME_COLOURS[outcome] ?? 'default'}>
      {t(`outcome.${outcome}`, { defaultValue: outcome })}
    </Tag>
  );
}

export function TriggerLabel({ trigger }: { trigger: JobTrigger }) {
  const { t } = useTranslation(NS);
  return <>{t(`trigger.${trigger}`, { defaultValue: trigger })}</>;
}
