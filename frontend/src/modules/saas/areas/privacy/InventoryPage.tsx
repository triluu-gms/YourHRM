import { useState } from 'react';
import { Alert, Button, Card, Input, Select, Space, Table, Tag, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { matchesQuery } from '@/shared/navigation';
import { privacyApi, type InventoryEntry, type Processor } from './api';
import { useInventory } from './queries';
import { CodeLabel, download, useBilingual, usePeriod } from './components';
import { PRIVACY_NS } from './i18n';

/** Personal-data inventory of every module, with the Excel export and the modules not yet registered (US-SAAS-038). */
export function InventoryPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const name = useBilingual();
  const period = usePeriod();
  const q = useInventory();
  const [text, setText] = useState('');
  const [module, setModule] = useState<string | undefined>();
  const [classification, setClassification] = useState<string | undefined>();
  const [exporting, setExporting] = useState(false);
  const inv = q.data;

  const exportExcel = async () => {
    setExporting(true);
    try {
      await download(privacyApi.inventoryExcel, 'personal-data-inventory.xlsx');
    } catch (e) {
      feedback.failed(e);
    } finally {
      setExporting(false);
    }
  };

  const entries = (inv?.entries ?? []).filter(
    (e) =>
      (!module || e.module === module) &&
      (!classification || e.classification === classification) &&
      (!text || matchesQuery(`${e.code} ${e.nameVi} ${e.nameEn ?? ''} ${e.fields.join(' ')}`, text)),
  );
  const modules = [...new Set((inv?.entries ?? []).map((e) => e.module))].sort();

  return (
    <div>
      <PageHeader
        title={t('inventory.title')}
        subTitle={t('inventory.subTitle')}
        extra={
          <Button icon={<DownloadOutlined />} loading={exporting} onClick={() => void exportExcel()}>
            {t('inventory.export')}
          </Button>
        }
      />
      {inv && inv.missingModules.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('inventory.missingTitle', { count: inv.missingModules.length })}
          description={
            <Space wrap>
              {inv.missingModules.map((m) => (
                <Tag key={m} color="orange">
                  <CodeLabel group="module" code={m} />
                </Tag>
              ))}
              <Typography.Text type="secondary">{t('inventory.missingHint')}</Typography.Text>
            </Space>
          }
        />
      ) : null}
      {inv && inv.categoriesWithoutRetention.length > 0 ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('inventory.withoutRetention', { categories: inv.categoriesWithoutRetention.join(', ') })}
        />
      ) : null}
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear aria-label={t('inventory.search')} placeholder={t('inventory.search')} style={{ width: 260 }} onSearch={setText} onChange={(e) => !e.target.value && setText('')} />
        <Select
          allowClear
          aria-label={t('field.module')}
          placeholder={t('field.module')}
          style={{ width: 200 }}
          value={module}
          onChange={setModule}
          options={modules.map((m) => ({ value: m, label: t(`module.${m}`, { defaultValue: m }) }))}
        />
        <Select
          allowClear
          aria-label={t('inventory.classification')}
          placeholder={t('inventory.classification')}
          style={{ width: 180 }}
          value={classification}
          onChange={setClassification}
          options={['BASIC', 'SENSITIVE'].map((c) => ({ value: c, label: t(`classification.${c}`) }))}
        />
      </Space>
      <DataTable<InventoryEntry>
        rowKey={(e) => `${e.module}:${e.code}`}
        data={entries}
        isLoading={q.isLoading}
        error={q.error}
        expandable={{
          expandedRowRender: (e) => (
            <Space direction="vertical" size={4}>
              <span>
                <b>{t('inventory.fields')}:</b> {e.fields.map((f) => <Tag key={f}>{f}</Tag>)}
              </span>
              {e.consentPurpose ? (
                <span>
                  <b>{t('inventory.consentPurpose')}:</b> {e.consentPurpose}
                </span>
              ) : null}
              {e.retention ? (
                <span>
                  <b>{t('retention.anchor')}:</b> <CodeLabel group="anchor" code={e.retention.anchorEvent} /> · <b>{t('retention.action')}:</b>{' '}
                  <CodeLabel group="retentionAction" code={e.retention.action} />
                </span>
              ) : null}
            </Space>
          ),
        }}
        columns={[
          { title: t('field.module'), dataIndex: 'module', render: (m: string) => <CodeLabel group="module" code={m} /> },
          { title: t('inventory.category'), dataIndex: 'code', render: (c: string, e) => <span title={c}>{name(e.nameVi, e.nameEn)}</span> },
          {
            title: t('inventory.classification'),
            dataIndex: 'classification',
            render: (c: string) => <CodeLabel group="classification" code={c} color={c === 'SENSITIVE' ? 'red' : 'blue'} />,
          },
          { title: t('inventory.lawfulBasis'), dataIndex: 'lawfulBasis', render: (b?: string | null) => <CodeLabel group="lawfulBasis" code={b} /> },
          { title: t('inventory.purpose'), key: 'purpose', render: (_, e) => name(e.purposeVi, e.purposeEn) || '—' },
          {
            title: t('retention.period'),
            key: 'retention',
            render: (_, e) =>
              e.retention?.retentionPeriod ? (
                period(e.retention.retentionPeriod)
              ) : (
                <Tag color="orange">{t('inventory.noRetention')}</Tag>
              ),
          },
          { title: t('retention.legalFloor'), key: 'floor', render: (_, e) => period(e.retention?.legalFloor) },
        ]}
      />
      <Card size="small" title={t('inventory.processors')} style={{ marginTop: 16 }}>
        <Typography.Paragraph>
          <b>{t('inventory.hosting')}:</b> {inv?.hostingLocation ?? '—'}
        </Typography.Paragraph>
        <Table<Processor>
          size="small"
          rowKey="name"
          pagination={false}
          dataSource={inv?.processors ?? []}
          columns={[
            { title: t('inventory.processorName'), dataIndex: 'name' },
            { title: t('inventory.processorRole'), dataIndex: 'role', render: (r: string) => <CodeLabel group="processorRole" code={r} /> },
            { title: t('inventory.processorService'), dataIndex: 'service' },
            { title: t('inventory.processorLocation'), dataIndex: 'location' },
          ]}
        />
      </Card>
    </div>
  );
}
