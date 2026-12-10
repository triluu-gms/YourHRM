import { Alert, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import type { RetentionPolicyRow } from './api';
import { useRetentionRegister } from './queries';
import { CodeLabel, usePeriod } from './components';
import { PRIVACY_NS } from './i18n';

/** Retention period and legal floor per data category, read-only for the tenant (US-SAAS-039, no purge in P1). */
export function RetentionRegisterPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const period = usePeriod();
  const q = useRetentionRegister();
  return (
    <div>
      <PageHeader title={t('retention.title')} subTitle={t('retention.subTitle')} />
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('retention.readOnly')} />
      <DataTable<RetentionPolicyRow>
        rowKey="dataCategory"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('retention.category'), dataIndex: 'dataCategory', render: (c: string) => <CodeLabel group="dataCategory" code={c} /> },
          { title: t('retention.period'), dataIndex: 'retentionPeriod', render: (p: string) => period(p) },
          { title: t('retention.legalFloor'), dataIndex: 'legalFloor', render: (p?: string | null) => period(p) },
          { title: t('retention.anchor'), dataIndex: 'anchorEvent', render: (a?: string | null) => <CodeLabel group="anchor" code={a} /> },
          { title: t('retention.action'), dataIndex: 'action', render: (a?: string | null) => <CodeLabel group="retentionAction" code={a} color="default" /> },
          {
            title: t('retention.source'),
            dataIndex: 'global',
            render: (g: boolean) => (g ? <Tag>{t('retention.platform')}</Tag> : <Tag color="blue">{t('retention.tenant')}</Tag>),
          },
        ]}
      />
    </div>
  );
}
