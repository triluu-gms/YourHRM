import { Card, Spin } from 'antd';
import { useParams } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DescriptionList, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { useRun } from '../queries';
import { ConsoleProblem, ConsoleStatus } from '../common';
import { ProvisioningSteps } from './ProvisioningSteps';

/** One provisioning run (`GET /platform/tenants/provisioning-runs/{runId}`): outcome and steps (US-SAAS-004). */
export function ProvisioningRunPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const { runId } = useParams({ strict: false }) as { runId: string };
  const q = useRun(runId);
  const run = q.data;
  return (
    <div>
      <PageHeader
        title={t('run.title')}
        breadcrumb={[
          { label: t('catalogue.title'), to: '/platform/tenants' },
          ...(run ? [{ label: run.request?.name ?? run.tenantId, to: `/platform/tenants/${run.tenantId}` }] : []),
          { label: t('run.title') },
        ]}
      />
      <ConsoleProblem error={q.error} />
      {q.isLoading ? <Spin /> : null}
      {run ? (
        <Card size="small">
          <DescriptionList
            size="small"
            column={{ xs: 1, md: 2 }}
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.status'), value: <ConsoleStatus status={run.status} /> },
              { label: t('run.startedAt'), value: formatDateTime(run.startedAt) },
              { label: t('run.finishedAt'), value: formatDateTime(run.finishedAt) },
              { label: t('run.duration'), value: run.durationMs != null ? t('run.seconds', { seconds: Math.round(run.durationMs / 1000) }) : null },
            ]}
          />
          <ProvisioningSteps run={run} />
        </Card>
      ) : null}
    </div>
  );
}
