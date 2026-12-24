import { useState } from 'react';
import { Alert, Button, Card, Collapse, DatePicker, Form, Select, Space, Table, Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { iso, LegalEntityName, LegalEntitySelect } from '../../common';
import type { ApplyResult, Section } from './api';
import { useApplyTemplate, useStarterTemplate, useTemplateApplications } from './queries';
import { COSTING_NS } from './i18n';

function SectionView({ title, s }: { title: string; s?: Section }) {
  const { t } = useTranslation(COSTING_NS);
  if (!s) return null;
  return (
    <div style={{ marginBottom: 8 }}>
      <Typography.Text strong>{title}</Typography.Text>{' '}
      <Typography.Text type="secondary">{t('template.counts', { created: s.created.length, existing: s.existing.length })}</Typography.Text>
      <div>
        {s.created.map((c) => (
          <Tag key={c} color="green">
            {c}
          </Tag>
        ))}
      </div>
    </div>
  );
}

/** The Vietnamese starter template (BR-PAY-011): preview, apply (idempotent) and history. */
export function StarterTemplatePage() {
  const { t } = useTranslation(COSTING_NS);
  const fb = useFeedback();
  const template = useStarterTemplate();
  const history = useTemplateApplications();
  const apply = useApplyTemplate();
  const [form] = Form.useForm<{ legalEntityId?: UUID; chartOfAccounts: string; validFrom: Dayjs }>();
  const [result, setResult] = useState<ApplyResult | null>(null);

  const run = async () => {
    const v = form.getFieldsValue();
    try {
      const r = await apply.mutateAsync({ legalEntityId: v.legalEntityId ?? null, chartOfAccounts: v.chartOfAccounts, validFrom: iso(v.validFrom) });
      setResult(r);
      fb.done(t('template.applied'));
    } catch {
      setResult(null);
    }
  };

  return (
    <div>
      <PageHeader title={t('template.title')} subTitle={t('template.subTitle')} />
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('template.hint')} />
      <Card size="small" title={t('template.applyTitle')} style={{ marginBottom: 16 }}>
        <Form form={form} layout="inline" initialValues={{ chartOfAccounts: 'TT99', validFrom: dayjs().startOf('month') }}>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')}>
            <LegalEntitySelect style={{ width: 240 }} />
          </Form.Item>
          <Form.Item name="chartOfAccounts" label={t('field.chart')}>
            <Select style={{ width: 140 }} options={['TT99', 'TT200', 'TT133'].map((c) => ({ value: c, label: t(`chart.${c}`) }))} />
          </Form.Item>
          <Form.Item name="validFrom" label={t('field.validFrom')}>
            <DatePicker allowClear={false} />
          </Form.Item>
          <Button type="primary" onClick={run} loading={apply.isPending}>
            {t('template.apply')}
          </Button>
        </Form>
        {apply.error ? <ProblemAlert error={apply.error} style={{ marginTop: 8 }} /> : null}
        {result ? (
          <div style={{ marginTop: 12 }} data-testid="template-result">
            <SectionView title={t('template.components')} s={result.components} />
            <SectionView title={t('template.structures')} s={result.structures} />
            <SectionView title={t('template.glMappings')} s={result.glMappings} />
            {result.warnings.length > 0 ? <Alert type="warning" showIcon message={result.warnings.join(' · ')} /> : null}
          </div>
        ) : null}
      </Card>
      {template.data ? (
        <Collapse
          style={{ marginBottom: 16 }}
          items={[
            {
              key: 'content',
              label: t('template.content', { version: template.data.version }),
              children: (
                <>
                  <Table
                    size="small"
                    rowKey="code"
                    pagination={false}
                    dataSource={template.data.components}
                    columns={[
                      { title: t('field.code'), dataIndex: 'code' },
                      { title: t('field.name'), dataIndex: 'nameVi' },
                      { title: t('field.type'), dataIndex: 'type' },
                      { title: t('field.method'), dataIndex: 'calcMethod' },
                    ]}
                  />
                  <Space direction="vertical" style={{ marginTop: 12 }}>
                    {template.data.structures.map((s) => (
                      <span key={s.code}>
                        <strong>{s.code}</strong> ({s.employeeCategoryCode}): {s.components.join(', ')}
                      </span>
                    ))}
                  </Space>
                </>
              ),
            },
          ]}
        />
      ) : null}
      <Typography.Title level={5}>{t('template.history')}</Typography.Title>
      <Table
        size="small"
        rowKey="id"
        loading={history.isLoading}
        dataSource={history.data ?? []}
        pagination={false}
        columns={[
          { title: t('template.appliedAt'), dataIndex: 'appliedAt', render: (d: string) => formatDateTime(d) },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => <LegalEntityName id={id} /> },
          { title: t('field.chart'), dataIndex: 'chartOfAccounts' },
          { title: t('field.validFrom'), dataIndex: 'validFrom' },
          {
            title: t('template.created'),
            key: 'created',
            render: (_, r) =>
              (r.result.components?.created.length ?? 0) + (r.result.structures?.created.length ?? 0) + (r.result.glMappings?.created.length ?? 0),
          },
        ]}
      />
    </div>
  );
}
