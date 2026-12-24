import { Button, Card, Checkbox, DatePicker, Form, InputNumber, Radio, Select, Space, Table, Typography } from 'antd';
import { CalculatorOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DescriptionList, MoneyInput, PageHeader, ProblemAlert } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { iso, LegalEntitySelect } from '../../common';
import { useEstimate } from './queries';
import { COSTING_NS } from './i18n';

interface Values {
  basis: 'GROSS' | 'NET';
  amount: number;
  legalEntityId?: UUID;
  region?: string;
  taxResidency: string;
  dependants?: number;
  insured: boolean;
  asOf?: Dayjs | null;
}

/** Pay cost estimate (BR-PAY-124): gross ↔ net and the employer cost of a hypothetical monthly salary. */
export function CostEstimatePage() {
  const { t } = useTranslation(COSTING_NS);
  const [form] = Form.useForm<Values>();
  const estimate = useEstimate();
  const run = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    estimate.mutate({
      basis: v.basis,
      amount: v.amount,
      legalEntityId: v.legalEntityId ?? null,
      region: v.region ?? null,
      taxResidency: v.taxResidency,
      dependants: v.dependants ?? 0,
      insured: v.insured,
      asOf: iso(v.asOf ?? null),
    });
  };
  const r = estimate.data;
  return (
    <div>
      <PageHeader title={t('estimate.title')} subTitle={t('estimate.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form<Values> form={form} layout="vertical" initialValues={{ basis: 'GROSS', taxResidency: 'RESIDENT', insured: true, dependants: 0 }}>
          <Space wrap align="start">
            <Form.Item name="basis" label={t('estimate.basis')}>
              <Radio.Group options={[{ value: 'GROSS', label: 'GROSS' }, { value: 'NET', label: 'NET' }]} />
            </Form.Item>
            <Form.Item name="amount" label={t('estimate.amount')} rules={[{ required: true }]} style={{ width: 200 }}>
              <MoneyInput />
            </Form.Item>
            <Form.Item name="legalEntityId" label={t('field.legalEntity')} style={{ width: 240 }}>
              <LegalEntitySelect />
            </Form.Item>
            <Form.Item name="region" label={t('estimate.region')} style={{ width: 120 }}>
              <Select allowClear options={['I', 'II', 'III', 'IV'].map((x) => ({ value: x, label: x }))} />
            </Form.Item>
            <Form.Item name="taxResidency" label={t('estimate.residency')} style={{ width: 180 }}>
              <Select options={['RESIDENT', 'NON_RESIDENT'].map((x) => ({ value: x, label: t(`residency.${x}`) }))} />
            </Form.Item>
            <Form.Item name="dependants" label={t('estimate.dependants')}>
              <InputNumber min={0} max={20} />
            </Form.Item>
            <Form.Item name="asOf" label={t('estimate.asOf')}>
              <DatePicker picker="month" />
            </Form.Item>
          </Space>
          <Form.Item name="insured" valuePropName="checked">
            <Checkbox>{t('estimate.insured')}</Checkbox>
          </Form.Item>
          <Button type="primary" icon={<CalculatorOutlined />} onClick={run} loading={estimate.isPending}>
            {t('estimate.run')}
          </Button>
        </Form>
      </Card>
      {estimate.error ? <ProblemAlert error={estimate.error} /> : null}
      {r ? (
        <>
          <DescriptionList
            items={[
              { label: t('estimate.gross'), value: <span data-testid="estimate-gross">{formatMoney(r.gross)}</span> },
              { label: t('estimate.net'), value: formatMoney(r.net) },
              { label: t('estimate.employeeInsurance'), value: formatMoney(r.employeeInsurance) },
              { label: t('estimate.pit'), value: formatMoney(r.pit) },
              { label: t('estimate.employerInsurance'), value: formatMoney(r.employerInsurance) },
              { label: t('estimate.tradeUnionFee'), value: formatMoney(r.tradeUnionFee) },
              { label: t('estimate.employerCost'), value: <strong>{formatMoney(r.employerCost)}</strong> },
            ]}
          />
          {r.warnings.length > 0 ? <Typography.Text type="warning">{r.warnings.join(' · ')}</Typography.Text> : null}
          <Table
            size="small"
            style={{ marginTop: 12 }}
            rowKey={(l) => `${l.kind}:${l.code}`}
            pagination={false}
            dataSource={r.lines}
            columns={[
              { title: t('field.code'), dataIndex: 'code' },
              { title: t('field.name'), dataIndex: 'name' },
              { title: t('field.type'), dataIndex: 'kind' },
              { title: t('estimate.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}
