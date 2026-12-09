import { Alert, Steps, Typography } from 'antd';
import { LoadingOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { PROVISIONING_STEPS, type Run } from '../api';
import { ConsoleStatus } from '../common';

/**
 * Step-by-step progress of a provisioning run (US-SAAS-004): the saga's eight steps, each DONE / FAILED / not reached,
 * and the outcome. While the synchronous call is still running (`running`), every step shows as pending.
 */
export function ProvisioningSteps({ run, running }: { run?: Run | null; running?: boolean }) {
  const { t } = useTranslation(CONSOLE_NS);
  const steps = run?.steps ?? [];
  const byName = new Map(steps.map((s) => [s.step, s]));
  const failedIndex = PROVISIONING_STEPS.findIndex((s) => byName.get(s)?.status === 'FAILED');
  const doneCount = PROVISIONING_STEPS.filter((s) => byName.get(s)?.status === 'DONE').length;

  return (
    <div>
      {run ? (
        <RunOutcome run={run} />
      ) : running ? (
        <Alert type="info" showIcon icon={<LoadingOutlined />} message={t('provision.running')} style={{ marginBottom: 16 }} />
      ) : null}
      <Steps
        direction="vertical"
        size="small"
        current={running && !run ? 0 : failedIndex >= 0 ? failedIndex : doneCount}
        items={PROVISIONING_STEPS.map((name, i) => {
          const s = byName.get(name);
          const status =
            s?.status === 'DONE'
              ? 'finish'
              : s?.status === 'FAILED'
                ? 'error'
                : running && !run && i === 0
                  ? 'process'
                  : 'wait';
          return {
            title: t(`step.${name}`),
            status,
            icon: running && !run && i === 0 ? <LoadingOutlined /> : undefined,
            description: s ? (
              <span>
                {s.finishedAt ? formatDateTime(s.finishedAt) : null}
                {s.error ? (
                  <Typography.Text type="danger" style={{ display: 'block' }}>
                    {s.error}
                  </Typography.Text>
                ) : null}
              </span>
            ) : undefined,
          };
        })}
      />
    </div>
  );
}

function RunOutcome({ run }: { run: Run }) {
  const { t } = useTranslation(CONSOLE_NS);
  const seconds = run.durationMs != null ? Math.round(run.durationMs / 100) / 10 : null;
  if (run.status === 'SUCCEEDED') {
    return (
      <Alert
        type="success"
        showIcon
        style={{ marginBottom: 16 }}
        message={t('provision.succeeded', { seconds: seconds ?? '—' })}
        description={
          <Link to="/platform/tenants/$tenantId" params={{ tenantId: run.tenantId }}>
            {t('provision.openTenant')}
          </Link>
        }
      />
    );
  }
  if (run.status === 'RUNNING') {
    return <Alert type="info" showIcon style={{ marginBottom: 16 }} message={<ConsoleStatus status={run.status} />} />;
  }
  return (
    <Alert
      type={run.status === 'ROLLBACK_FAILED' ? 'error' : 'warning'}
      showIcon
      style={{ marginBottom: 16 }}
      message={t(`provision.outcome.${run.status}`, { defaultValue: run.status })}
      description={run.error ?? undefined}
    />
  );
}
