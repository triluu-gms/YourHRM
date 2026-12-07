import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Select, Space, Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { iso, LegalEntitySelect, PAY_NS } from '../../common';
import { useLegalValues } from './queries';
import { legalValueLines, unwrapLegalValue } from './legalValueFormat';
import { FORMULAS_NS } from './i18n';

interface Values {
  legalEntityId: UUID;
  range: [Dayjs, Dayjs];
  keys?: string[];
}

interface Row {
  key: string;
  value: unknown;
  missing: boolean;
  midPeriod: boolean;
  overridden: boolean;
}


/**
 * The legal parameters (Legal Parameter Service) a payroll run of a legal entity would read for a date range: the
 * keys the configuration references plus any key asked for, with missing keys, mid-period changes and overrides.
 */
export function LegalValuesPage() {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [form] = Form.useForm<Values>();
  const [params, setParams] = useState<{ legalEntityId: UUID; from: string; to: string; key?: string[] } | null>(null);
  const q = useLegalValues(params);
  const d = q.data;
  const rows: Row[] = d
    ? Array.from(new Set([...d.keys, ...Object.keys(d.values), ...d.missing]))
        .sort()
        .map((key) => {
          const { value, overridden } = unwrapLegalValue(d.values[key]);
          return {
            key,
            value,
            missing: d.missing.includes(key),
            midPeriod: d.midPeriodChanges.includes(key),
            overridden: overridden || d.overridden.includes(key),
          };
        })
    : [];

  return (
    <div>
      <PageHeader title={tf('legal.title')} subTitle={tf('legal.subTitle')}>
        <Form<Values>
          form={form}
          layout="inline"
          initialValues={{ range: [dayjs().startOf('month'), dayjs().endOf('month')] }}
          onFinish={(v) =>
            setParams({
              legalEntityId: v.legalEntityId,
              from: iso(v.range[0]) as string,
              to: iso(v.range[1]) as string,
              key: v.keys && v.keys.length > 0 ? v.keys : undefined,
            })
          }
        >
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: tp('common.legalEntityRequired') }]}>
            <LegalEntitySelect style={{ width: 260 }} />
          </Form.Item>
          <Form.Item name="range" label={tf('legal.range')} rules={[{ required: true }]}>
            <DatePicker.RangePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="keys" label={tf('legal.extraKeys')}>
            <Select mode="tags" style={{ width: 260 }} placeholder="pit.meal_allowance_cap" tokenSeparators={[',', ' ']} />
          </Form.Item>
          <Form.Item>
            <Button type="primary" htmlType="submit" loading={q.isFetching}>
              {tf('legal.show')}
            </Button>
          </Form.Item>
        </Form>
      </PageHeader>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {d ? (
        <>
          <Space direction="vertical" style={{ width: '100%', marginBottom: 12 }}>
            <Typography.Text type="secondary">{tf('legal.pack', { version: d.packVersion })}</Typography.Text>
            {d.missing.length > 0 ? <Alert type="error" showIcon message={tf('legal.missingAlert', { count: d.missing.length })} /> : null}
            {d.midPeriodChanges.length > 0 ? (
              <Alert type="warning" showIcon message={tf('legal.midPeriodAlert', { count: d.midPeriodChanges.length })} />
            ) : null}
          </Space>
          <DataTable<Row>
            rowKey="key"
            data={rows}
            columns={[
              { title: tf('legal.key'), dataIndex: 'key', render: (k: string) => <code>{k}</code> },
              {
                title: tf('legal.value'),
                key: 'value',
                render: (_, r) => (
                  <Space direction="vertical" size={0}>
                    {legalValueLines(r.key, r.value, (from) => tf('legal.above', { from })).map((line, i) => (
                      <span key={i}>{line}</span>
                    ))}
                  </Space>
                ),
              },
              {
                title: tf('legal.notes'),
                key: 'notes',
                render: (_, r) => (
                  <Space size={[0, 4]} wrap>
                    {r.missing ? <Tag color="red">{tf('legal.missing')}</Tag> : null}
                    {r.midPeriod ? <Tag color="orange">{tf('legal.midPeriod')}</Tag> : null}
                    {r.overridden ? <Tag color="purple">{tf('legal.overridden')}</Tag> : null}
                  </Space>
                ),
              },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}
