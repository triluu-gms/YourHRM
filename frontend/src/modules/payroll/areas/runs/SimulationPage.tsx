import { useState } from 'react';
import { Alert, AutoComplete, Button, Card, Checkbox, Col, Collapse, Form, InputNumber, Row, Select, Space, Table, Tag, Typography } from 'antd';
import { CalculatorOutlined, DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DescriptionList, MoneyInput, PageHeader, ProblemAlert } from '@/shared/components';
import { formatDate, formatMoney, formatNumber, formatPercent, formatRate, isPercentRate } from '@/shared/format';
import { EmployeeSelect, PAY_NS, PayComponentSelect, PayGroupPicker, PayPeriodSelect } from '../../common';
import type { Contribution, SimLine, SimulationRequest, SimulationView } from './api';
import { useSimulate } from './queries';
import { ComponentLabel, ExceptionMessage, money, SeverityTag, useContributionLabels, useLineDetail } from './components';
import { RUNS_NS } from './i18n';
import { ResidencyTag } from '../pit/components';

/** Attendance categories the kernel reads (`CalcInput`); others may be typed. */
const ATT_CATEGORIES = [
  'WORKED_DAYS',
  'HOLIDAY_DAYS',
  'PAID_LEAVE_DAYS.ANNUAL',
  'UNPAID_DAYS.PERSONAL',
  'SI_LEAVE_DAYS.SICK',
  'SI_LEAVE_DAYS.MATERNITY',
  'NIGHT_HOURS',
  'OT_HOURS.OT-WD',
  'OT_HOURS.OT-RD',
  'OT_HOURS.OT-PH',
];

interface Values {
  employmentId: UUID;
  payGroupId?: UUID;
  payPeriodId: UUID;
  ignoreTimesheet?: boolean;
  asAdditionalPayment?: boolean;
  overrideSalary?: boolean;
  payBasis?: 'GROSS' | 'NET';
  baseSalaryAmount?: number | null;
  agreedNetAmount?: number | null;
  siSalaryAmount?: number | null;
  probationPct?: number | null;
  allowances?: { componentCode?: string; amount?: number | null; inSiSalary?: boolean }[];
  attendance?: { category?: string; quantity?: number | null }[];
  inputs?: { componentCode?: string; amount?: number | null }[];
}

/** One employee's payslip for a period without a run, with what-if salary / attendance / inputs (US-PAY-043). */
export function SimulationPage() {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [form] = Form.useForm<Values>();
  const simulate = useSimulate();
  const payGroupId = Form.useWatch('payGroupId', form);
  const overrideSalary = Form.useWatch('overrideSalary', form);
  const payBasis = Form.useWatch('payBasis', form) ?? 'GROSS';
  const [result, setResult] = useState<SimulationView | null>(null);

  const run = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body: SimulationRequest = {
      employmentId: v.employmentId,
      payPeriodId: v.payPeriodId,
      ignoreTimesheet: !!v.ignoreTimesheet,
      asAdditionalPayment: !!v.asAdditionalPayment,
      salary: v.overrideSalary
        ? {
            payBasis: v.payBasis ?? 'GROSS',
            baseSalaryAmount: v.baseSalaryAmount ?? null,
            agreedNetAmount: v.payBasis === 'NET' ? (v.agreedNetAmount ?? null) : null,
            siSalaryAmount: v.siSalaryAmount ?? null,
            probationPct: v.probationPct ?? null,
            allowances: (v.allowances ?? [])
              .filter((a) => a.componentCode && a.amount != null)
              .map((a) => ({ componentCode: a.componentCode as string, amount: a.amount as number, inSiSalary: !!a.inSiSalary })),
          }
        : null,
      attendance: (v.attendance ?? [])
        .filter((a) => a.category && a.quantity != null)
        .map((a) => ({ category: (a.category as string).trim().toUpperCase(), quantity: a.quantity as number })),
      inputs: (v.inputs ?? []).filter((i) => i.componentCode && i.amount != null).map((i) => ({ componentCode: i.componentCode as string, amount: i.amount as number })),
    };
    try {
      setResult(await simulate.mutateAsync(body));
    } catch {
      setResult(null);
    }
  };

  return (
    <div>
      <PageHeader title={tr('sim.title')} subTitle={tr('sim.subTitle')} />
      <Row gutter={24}>
        <Col xs={24} xl={10}>
          <Card size="small">
            <Form<Values>
              form={form}
              layout="vertical"
              initialValues={{ payBasis: 'GROSS', allowances: [], attendance: [], inputs: [] }}
              onValuesChange={(c: Partial<Values>) => {
                if ('payGroupId' in c) form.setFieldValue('payPeriodId', undefined);
              }}
            >
              <Form.Item name="employmentId" label={tr('field.employee')} rules={[{ required: true, message: tr('sim.employeeRequired') }]}>
                <EmployeeSelect />
              </Form.Item>
              <Row gutter={12}>
                <Col span={12}>
                  <Form.Item name="payGroupId" label={tp('period.payGroup')} rules={[{ required: true, message: tr('create.payGroupRequired') }]}>
                    <PayGroupPicker />
                  </Form.Item>
                </Col>
                <Col span={12}>
                  <Form.Item name="payPeriodId" label={tp('period.period')} rules={[{ required: true, message: tr('create.periodRequired') }]}>
                    <PayPeriodSelect payGroupId={payGroupId} />
                  </Form.Item>
                </Col>
              </Row>
              <Form.Item name="ignoreTimesheet" valuePropName="checked" extra={tr('sim.ignoreTimesheetHint')}>
                <Checkbox>{tr('sim.ignoreTimesheet')}</Checkbox>
              </Form.Item>
              <Form.Item name="asAdditionalPayment" valuePropName="checked" extra={tr('sim.asAdditionalPaymentHint')}>
                <Checkbox>{tr('sim.asAdditionalPayment')}</Checkbox>
              </Form.Item>
              <Collapse
                size="small"
                items={[
                  {
                    key: 'salary',
                    label: tr('sim.salary'),
                    children: (
                      <>
                        <Form.Item name="overrideSalary" valuePropName="checked">
                          <Checkbox>{tr('sim.overrideSalary')}</Checkbox>
                        </Form.Item>
                        {overrideSalary ? (
                          <>
                            <Row gutter={12}>
                              <Col span={12}>
                                <Form.Item name="payBasis" label={tr('field.payBasis')}>
                                  <Select options={['GROSS', 'NET'].map((b) => ({ value: b, label: b }))} />
                                </Form.Item>
                              </Col>
                              <Col span={12}>
                                <Form.Item name="probationPct" label={tr('sim.probationPct')}>
                                  <InputNumber min={0} max={100} style={{ width: '100%' }} addonAfter="%" />
                                </Form.Item>
                              </Col>
                              <Col span={12}>
                                <Form.Item name="baseSalaryAmount" label={tr('sim.baseSalary')}>
                                  <MoneyInput style={{ width: '100%' }} />
                                </Form.Item>
                              </Col>
                              {payBasis === 'NET' ? (
                                <Col span={12}>
                                  <Form.Item name="agreedNetAmount" label={tr('sim.agreedNet')}>
                                    <MoneyInput style={{ width: '100%' }} />
                                  </Form.Item>
                                </Col>
                              ) : null}
                              <Col span={12}>
                                <Form.Item name="siSalaryAmount" label={tr('sim.siSalary')}>
                                  <MoneyInput style={{ width: '100%' }} />
                                </Form.Item>
                              </Col>
                            </Row>
                            <Typography.Text strong>{tr('sim.allowances')}</Typography.Text>
                            <Form.List name="allowances">
                              {(fields, { add, remove }) => (
                                <>
                                  {fields.map((f) => (
                                    <Space key={f.key} align="baseline" style={{ display: 'flex' }}>
                                      <Form.Item name={[f.name, 'componentCode']} style={{ width: 220 }}>
                                        <PayComponentSelect valueKind="code" placeholder={tr('field.component')} />
                                      </Form.Item>
                                      <Form.Item name={[f.name, 'amount']}>
                                        <MoneyInput placeholder={tr('field.amount')} />
                                      </Form.Item>
                                      <Form.Item name={[f.name, 'inSiSalary']} valuePropName="checked">
                                        <Checkbox>{tr('sim.inSiSalary')}</Checkbox>
                                      </Form.Item>
                                      <Button type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} />
                                    </Space>
                                  ))}
                                  <Button type="dashed" size="small" icon={<PlusOutlined />} onClick={() => add({})}>
                                    {tr('sim.addAllowance')}
                                  </Button>
                                </>
                              )}
                            </Form.List>
                          </>
                        ) : null}
                      </>
                    ),
                  },
                  {
                    key: 'attendance',
                    label: tr('sim.attendance'),
                    children: (
                      <>
                        <Typography.Paragraph type="secondary">{tr('sim.attendanceHint')}</Typography.Paragraph>
                        <Form.List name="attendance">
                          {(fields, { add, remove }) => (
                            <>
                              {fields.map((f) => (
                                <Space key={f.key} align="baseline" style={{ display: 'flex' }}>
                                  <Form.Item name={[f.name, 'category']} style={{ width: 240 }}>
                                    <AutoComplete options={ATT_CATEGORIES.map((c) => ({ value: c }))} placeholder={tr('sim.category')} filterOption />
                                  </Form.Item>
                                  <Form.Item name={[f.name, 'quantity']}>
                                    <InputNumber min={0} placeholder={tr('field.quantity')} />
                                  </Form.Item>
                                  <Button type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} />
                                </Space>
                              ))}
                              <Button type="dashed" size="small" icon={<PlusOutlined />} onClick={() => add({})}>
                                {tr('sim.addAttendance')}
                              </Button>
                            </>
                          )}
                        </Form.List>
                      </>
                    ),
                  },
                  {
                    key: 'inputs',
                    label: tr('sim.inputs'),
                    children: (
                      <Form.List name="inputs">
                        {(fields, { add, remove }) => (
                          <>
                            {fields.map((f) => (
                              <Space key={f.key} align="baseline" style={{ display: 'flex' }}>
                                <Form.Item name={[f.name, 'componentCode']} style={{ width: 240 }}>
                                  <PayComponentSelect valueKind="code" placeholder={tr('field.component')} />
                                </Form.Item>
                                <Form.Item name={[f.name, 'amount']}>
                                  <MoneyInput placeholder={tr('field.amount')} />
                                </Form.Item>
                                <Button type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} />
                              </Space>
                            ))}
                            <Button type="dashed" size="small" icon={<PlusOutlined />} onClick={() => add({})}>
                              {tr('sim.addInput')}
                            </Button>
                          </>
                        )}
                      </Form.List>
                    ),
                  },
                ]}
              />
              <Button type="primary" icon={<CalculatorOutlined />} style={{ marginTop: 16 }} loading={simulate.isPending} onClick={() => void run()}>
                {tr('sim.run')}
              </Button>
            </Form>
          </Card>
        </Col>
        <Col xs={24} xl={14}>
          {simulate.error ? <ProblemAlert error={simulate.error} style={{ marginBottom: 12 }} /> : null}
          {result ? <SimulationResult view={result} /> : <Alert type="info" showIcon message={tr('sim.empty')} />}
        </Col>
      </Row>
    </div>
  );
}

/** "2026-12-01" → "12/2026". */
function monthLabel(month?: string | null): string {
  return month ? `${month.slice(5, 7)}/${month.slice(0, 4)}` : '';
}

/**
 * The quantity of a simulated line (FE-BUG-032): the basis of a percentage line (insurance basis) and the assessable
 * income of the PIT line are money; days and hours keep their decimals.
 */
function formatQuantity(l: SimLine): string {
  if (l.quantity === null || l.quantity === undefined) return '';
  return isPercentRate(l) || l.kind === 'TAX' ? formatMoney(l.quantity) : formatNumber(l.quantity);
}

function SimulationResult({ view }: { view: SimulationView }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const contribution = useContributionLabels();
  const lineDetail = useLineDetail();
  const r = view.result;
  const tot = r.totals;
  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <Card size="small" title={`${view.employeeNo} – ${view.fullName} · ${formatDate(view.period.periodStart)} – ${formatDate(view.period.periodEnd)}`}>
        <DescriptionList
          items={[
            { label: tr('totals.gross'), value: money(tot.gross) },
            { label: tr('sim.employeeInsurance'), value: money(tot.employeeInsurance) },
            { label: tr('field.taxable'), value: money(tot.taxableIncome) },
            { label: tr('sim.familyDeduction'), value: money(tot.familyDeduction) },
            { label: tr('sim.assessable'), value: money(tot.assessable) },
            { label: tr('totals.pit'), value: money(tot.pit) },
            { label: tr('field.deductions'), value: money(tot.deductions) },
            { label: tr('totals.net'), value: <b>{money(tot.net)}</b> },
            { label: tr('totals.siEmployer'), value: money(tot.employerInsurance) },
            { label: tr('sim.stdDays'), value: view.stdDays },
          ]}
        />
        {view.sources?.notes?.length ? (
          <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
            {view.sources.notes.join(' · ')}
          </Typography.Paragraph>
        ) : null}
      </Card>
      {r.exceptions.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          message={tr('sim.exceptions', { count: r.exceptions.length })}
          description={
            <Space direction="vertical">
              {r.exceptions.map((e) => (
                <span key={e.code}>
                  <SeverityTag severity={e.severity} /> <code>{e.code}</code> <ExceptionMessage code={e.code} message={e.message} />
                </span>
              ))}
            </Space>
          }
        />
      ) : null}
      <Card size="small" title={tr('employees.lines')}>
        <Table<SimLine>
          size="small"
          rowKey={(l) => `${l.code}-${l.segmentFrom ?? ''}-${l.segmentTo ?? ''}-${l.detail ?? ''}`}
          pagination={false}
          dataSource={r.lines}
          columns={[
            { title: tr('field.component'), key: 'c', render: (_, l) => <ComponentLabel code={l.code} name={l.name} information={l.kind === 'INFORMATION'} /> },
            { title: tr('field.quantity'), dataIndex: 'quantity', align: 'right', render: (_, l) => formatQuantity(l) },
            { title: tr('field.rate'), dataIndex: 'rate', align: 'right', render: (_, l) => formatRate(l) },
            { title: tr('field.amount'), dataIndex: 'amount', align: 'right', render: (v?: number | null) => <b>{money(v)}</b> },
            { title: tr('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
            { title: tr('field.exempt'), dataIndex: 'exempt', align: 'right', render: money },
            { title: tr('field.detail'), dataIndex: 'detail', render: (d?: string | null) => (d ? <Typography.Text type="secondary">{lineDetail(d)}</Typography.Text> : null) },
          ]}
        />
      </Card>
      {r.contributions.length > 0 ? (
        <Card size="small" title={tr('employees.contributions')}>
          <Table<Contribution>
            size="small"
            rowKey="type"
            pagination={false}
            dataSource={r.contributions}
            columns={[
              { title: tr('field.contributionType'), dataIndex: 'type', render: (c: string) => contribution.type(c) },
              { title: tr('field.basis'), dataIndex: 'basis', align: 'right', render: money },
              { title: tr('sim.rates'), key: 'r', align: 'right', render: (_, c) => `${formatPercent(c.eeRatePct ?? 0)} / ${formatPercent(c.erRatePct ?? 0)}` },
              { title: tr('field.employee'), dataIndex: 'employee', align: 'right', render: money },
              { title: tr('field.employer'), dataIndex: 'employer', align: 'right', render: money },
              { title: tr('field.contributionStatus'), key: 's', render: (_, c) => <Tag title={c.reason ?? undefined}>{contribution.status(c.status)}</Tag> },
            ]}
          />
        </Card>
      ) : null}
      {view.prior && view.prior.runs > 0 ? (
        <Card size="small" title={tr('sim.prior.title')} data-testid="sim-prior">
          <Typography.Paragraph type="secondary">{tr('sim.prior.hint', { month: monthLabel(view.prior.taxMonth) })}</Typography.Paragraph>
          <DescriptionList
            items={[
              { label: tr('sim.prior.runs'), value: view.prior.runs },
              { label: tr('sim.prior.taxableIncome'), value: money(view.prior.taxableIncome) },
              { label: tr('sim.prior.employeeInsurance'), value: money(view.prior.employeeInsurance) },
              { label: tr('sim.prior.otherDeductions'), value: money(view.prior.otherDeductions), hideEmpty: !view.prior.otherDeductions },
              { label: tr('sim.prior.pitWithheld'), value: money(view.prior.pitWithheld) },
              { label: tr('sim.prior.pitThisPayment'), value: <b>{money(r.totals.pit)}</b> },
            ]}
          />
        </Card>
      ) : null}
      {r.pit ? (
        <Card size="small" title={tr('sim.pit')}>
          <DescriptionList
            items={[
              { label: tr('sim.residency'), value: r.pit.residency ? <ResidencyTag residency={r.pit.residency} /> : null, hideEmpty: true },
              { label: tr('sim.method'), value: r.pit.method ? tr(`sim.methods.${r.pit.method}`, { defaultValue: r.pit.method }) : null, hideEmpty: true },
              { label: tr('field.taxable'), value: money(r.pit.taxable) },
              { label: tr('field.exempt'), value: money(r.pit.exempt) },
              { label: tr('sim.employeeInsurance'), value: money(r.pit.insurance) },
              { label: tr('sim.selfDeduction'), value: money(r.pit.selfDeduction) },
              { label: tr('sim.dependants'), value: r.pit.dependants },
              { label: tr('sim.dependantDeduction'), value: money(r.pit.dependantDeduction) },
              { label: tr('sim.assessable'), value: money(r.pit.assessable) },
              { label: tr('totals.pit'), value: <b>{money(r.pit.amount)}</b> },
            ]}
          />
        </Card>
      ) : null}
    </Space>
  );
}
