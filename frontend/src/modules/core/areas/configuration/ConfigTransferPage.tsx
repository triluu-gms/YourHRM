import { Alert, Button, Card, Checkbox, Input, Space, Table, Tag, Upload } from 'antd';
import { DownloadOutlined, UploadOutlined } from '@ant-design/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { formatDateTime } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import {
  CONFIG_SECTIONS,
  canApply,
  parseBundle,
  useConfigExport,
  useConfigImport,
  useTransferHistory,
  type ConfigBundle,
  type ConfigSection,
  type ImportResult,
  type PlanAction,
  type TransferHistoryItem,
} from './p2Api';
import { CONFIG_P2_NS } from './p2i18n';

const ACTION_COLOUR: Record<PlanAction, string> = {
  CREATE: 'green',
  UPDATE: 'blue',
  UNCHANGED: 'default',
  SKIPPED: 'default',
  ERROR: 'red',
};

/** Export the tenant configuration and import it in another environment, dry run first (NFR-CORE-013). */
export function ConfigTransferPage() {
  const { t } = useTranslation(CONFIG_P2_NS);
  const fb = useFeedback();
  const canImport = usePermission(P.CONFIG_IMPORT);
  const [sections, setSections] = useState<ConfigSection[]>([...CONFIG_SECTIONS]);
  const [sourceEnv, setSourceEnv] = useState('');
  const [bundle, setBundle] = useState<ConfigBundle | null>(null);
  const [badFile, setBadFile] = useState(false);
  const [plan, setPlan] = useState<ImportResult | null>(null);
  const exporter = useConfigExport();
  const importer = useConfigImport();
  const history = useTransferHistory();

  const doExport = async () => {
    try {
      const b = await exporter.mutateAsync({ sections, sourceEnv: sourceEnv || undefined });
      const url = URL.createObjectURL(new Blob([JSON.stringify(b, null, 2)], { type: 'application/json' }));
      const a = document.createElement('a');
      a.href = url;
      a.download = `yourhrm-core-config-${(b.exportedAt ?? '').slice(0, 10)}.json`;
      a.click();
      URL.revokeObjectURL(url);
      fb.done(t('transfer.exported'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const run = async (dryRun: boolean) => {
    if (!bundle) return;
    try {
      const r = await importer.mutateAsync({ bundle, dryRun });
      setPlan(r);
      if (!dryRun) fb.done(t('transfer.imported'));
    } catch {
      /* ProblemAlert below */
    }
  };

  return (
    <div>
      <PageHeader title={t('transfer.title')} subTitle={t('transfer.subtitle')} />
      <Card title={t('transfer.exportTitle')} style={{ marginBottom: 16 }}>
        <Checkbox.Group
          value={sections}
          onChange={(v) => setSections(v as ConfigSection[])}
          options={CONFIG_SECTIONS.map((s) => ({ value: s, label: t(`transfer.section.${s}`) }))}
        />
        <Space style={{ marginTop: 12 }}>
          <Input
            aria-label={t('transfer.sourceEnv')}
            placeholder={t('transfer.sourceEnv')}
            value={sourceEnv}
            onChange={(e) => setSourceEnv(e.target.value)}
            style={{ width: 200 }}
          />
          <Button type="primary" icon={<DownloadOutlined />} disabled={!sections.length} loading={exporter.isPending} onClick={() => void doExport()}>
            {t('transfer.export')}
          </Button>
        </Space>
      </Card>

      {canImport ? (
        <Card title={t('transfer.importTitle')} style={{ marginBottom: 16 }}>
          <Space direction="vertical" style={{ width: '100%' }}>
            <Upload
              accept=".json,application/json"
              maxCount={1}
              showUploadList={false}
              beforeUpload={async (file) => {
                const parsed = parseBundle(await file.text());
                setBundle(parsed);
                setBadFile(parsed === null);
                setPlan(null);
                importer.reset();
                return false;
              }}
            >
              <Button icon={<UploadOutlined />}>{t('transfer.pickFile')}</Button>
            </Upload>
            {badFile ? <Alert type="error" showIcon message={t('transfer.badFile')} /> : null}
            {bundle ? (
              <Alert
                type="info"
                showIcon
                message={t('transfer.bundleInfo', {
                  env: bundle.sourceEnv || '—',
                  at: formatDateTime(bundle.exportedAt),
                  count: Object.keys(bundle.sections).length,
                })}
              />
            ) : null}
            <Space>
              <Button disabled={!bundle} loading={importer.isPending && importer.variables?.dryRun} onClick={() => void run(true)}>
                {t('transfer.dryRun')}
              </Button>
              <ConfirmButton
                type="primary"
                danger
                title={t('transfer.applyConfirm')}
                disabled={!plan || !plan.dryRun || !canApply(plan)}
                loading={importer.isPending && importer.variables?.dryRun === false}
                onConfirm={() => run(false)}
              >
                {t('transfer.apply')}
              </ConfirmButton>
            </Space>
            {importer.error ? <ProblemAlert error={importer.error} /> : null}
            {plan ? <PlanTable plan={plan} /> : null}
          </Space>
        </Card>
      ) : null}

      <Card title={t('transfer.history')}>
        <DataTable<TransferHistoryItem>
          data={history.data}
          isLoading={history.isLoading}
          error={history.error}
          columns={[
            { title: t('transfer.field.at'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
            {
              title: t('transfer.field.direction'),
              key: 'direction',
              render: (_, h) => (
                <Space size={4}>
                  <Tag color={h.direction === 'EXPORT' ? 'blue' : 'green'}>{t(`transfer.direction.${h.direction}`)}</Tag>
                  {h.direction === 'IMPORT' && h.dryRun ? <Tag>{t('transfer.dryRunTag')}</Tag> : null}
                </Space>
              ),
            },
            { title: t('transfer.sourceEnv'), dataIndex: 'sourceEnv' },
            { title: t('transfer.field.sections'), dataIndex: 'sections', render: (v: string[]) => v.length },
            { title: 'SHA-256', dataIndex: 'bundleSha256', render: (v: string) => <code>{v.slice(0, 12)}…</code> },
          ]}
        />
      </Card>
    </div>
  );
}

function PlanTable({ plan }: { plan: ImportResult }) {
  const { t } = useTranslation(CONFIG_P2_NS);
  const errors = plan.items.filter((i) => i.action === 'ERROR').length;
  return (
    <div>
      {plan.applied ? (
        <Alert type="success" showIcon message={t('transfer.appliedInfo')} style={{ marginBottom: 8 }} />
      ) : errors ? (
        <Alert type="error" showIcon message={t('transfer.planErrors', { count: errors })} style={{ marginBottom: 8 }} />
      ) : null}
      <Table
        size="small"
        rowKey={(i) => `${i.section}/${i.key}`}
        pagination={{ pageSize: 50 }}
        dataSource={plan.items}
        columns={[
          { title: t('transfer.field.section'), dataIndex: 'section', render: (s: string) => t(`transfer.section.${s}`) },
          { title: t('transfer.field.key'), dataIndex: 'key' },
          {
            title: t('transfer.field.action'),
            dataIndex: 'action',
            render: (a: PlanAction) => <Tag color={ACTION_COLOUR[a]}>{t(`transfer.action.${a}`)}</Tag>,
          },
          { title: t('transfer.field.message'), dataIndex: 'message' },
        ]}
      />
    </div>
  );
}
