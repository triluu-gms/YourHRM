import { useState } from 'react';
import { Alert, Card, Descriptions, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader } from '@/shared/components';
import { CONSOLE_NS } from '../i18n';
import type { MaintenanceReport, PartitionResult } from '../api';
import { useRunMaintenance } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles } from '../common';
import { IdentityRealmsCard } from './IdentityRealmsCard';

/**
 * Platform maintenance on demand (PLATFORM_OPS): event-bus outbox/inbox partitions, the monthly partitions of the usage
 * records and the purge of finished jobs, as the nightly run does it; the report lists what each step did. Below, the
 * sync of the dedicated tenants' identity realms with the shared realm.
 */
export function MaintenancePage() {
  const { t } = useTranslation(CONSOLE_NS);
  const run = useRunMaintenance();
  const [report, setReport] = useState<MaintenanceReport | null>(null);
  const start = async () => {
    setReport(null);
    try {
      setReport(await run.mutateAsync());
    } catch {
      // shown below
    }
  };
  return (
    <div>
      <PageHeader
        title={t('maintenance.title')}
        subTitle={t('maintenance.subTitle')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
            <ConfirmButton type="primary" loading={run.isPending} title={t('maintenance.confirm')} onConfirm={start}>
              {t('maintenance.run')}
            </ConfirmButton>
          </PlatformRoleGate>
        }
      />
      <ConsoleProblem error={run.error} style={{ marginBottom: 16 }} />
      {report ? (
        <Card size="small" title={t('maintenance.report')}>
          {report.errors.length > 0 ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={t('maintenance.errors')}
              description={
                <ul style={{ margin: 0, paddingLeft: 16 }}>
                  {report.errors.map((e) => (
                    <li key={e}>{e}</li>
                  ))}
                </ul>
              }
            />
          ) : (
            <Alert type="success" showIcon style={{ marginBottom: 12 }} message={t('maintenance.ok')} />
          )}
          <Descriptions size="small" column={2} style={{ marginBottom: 12 }}>
            <Descriptions.Item label={t('maintenance.usagePartitions')}>{report.usagePartitionsCreated}</Descriptions.Item>
            <Descriptions.Item label={t('maintenance.jobsPurged')}>{report.jobsPurged}</Descriptions.Item>
          </Descriptions>
          <DataTable<PartitionResult>
            rowKey="parent"
            data={report.bus}
            columns={[
              { title: t('maintenance.table'), dataIndex: 'parent', render: (p: string) => <Typography.Text code>{p}</Typography.Text> },
              { title: t('maintenance.created'), dataIndex: 'created', align: 'right' },
              { title: t('maintenance.dropped'), dataIndex: 'dropped', align: 'right' },
              { title: t('maintenance.kept'), dataIndex: 'kept', align: 'right' },
            ]}
          />
        </Card>
      ) : (
        <Typography.Paragraph type="secondary">{t('maintenance.hint')}</Typography.Paragraph>
      )}
      <IdentityRealmsCard />
    </div>
  );
}
