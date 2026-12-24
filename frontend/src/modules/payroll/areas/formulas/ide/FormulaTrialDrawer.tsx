import { useState } from 'react';
import { Alert, Button, Checkbox, Drawer, Empty, Form, Radio, Space, Table, Typography } from 'antd';
import { ExperimentOutlined } from '@ant-design/icons';
import { useMutation } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DescriptionList, ProblemAlert } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { EmployeeSelect, PayGroupPicker, PayPeriodSelect } from '../../../common';
import type { Formula, FormulaVersion } from '../api';
import { formulaIdeApi, type Trial, type TrialRead } from './api';
import { YflCode } from './YflCode';
import { FORMULA_IDE_NS } from './i18n';

interface Values {
  source: string;
  employmentId: UUID;
  payGroupId?: UUID;
  payPeriodId: UUID;
  ignoreTimesheet?: boolean;
}

function show(v: unknown): string {
  if (v === null || v === undefined) return '—';
  if (typeof v === 'number') return formatMoney(v);
  if (typeof v === 'boolean') return v ? 'TRUE' : 'FALSE';
  return String(v);
}

/**
 * Tries a formula on one employee and pay period (BR-PAY-006): the text being written (`text`) or a saved version,
 * with the formula's result, the intermediate values it read, its effect on the components that use it and on the
 * totals. Nothing is stored.
 */
export function FormulaTrialDrawer({
  formula,
  versions,
  text,
  onClose,
}: {
  formula: Formula;
  versions: FormulaVersion[];
  text?: string;
  onClose: () => void;
}) {
  const { t } = useTranslation(FORMULA_IDE_NS);
  const [form] = Form.useForm<Values>();
  const payGroupId = Form.useWatch('payGroupId', form);
  const source = Form.useWatch('source', form);
  const trial = useMutation({ mutationFn: (body: Parameters<typeof formulaIdeApi.trial>[1]) => formulaIdeApi.trial(formula.id, body) });
  const [result, setResult] = useState<Trial | null>(null);

  const run = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      setResult(
        await trial.mutateAsync({
          employmentId: v.employmentId,
          payPeriodId: v.payPeriodId,
          ignoreTimesheet: !!v.ignoreTimesheet,
          ...(v.source === 'TEXT' ? { expression: text ?? '' } : { versionId: v.source }),
        }),
      );
    } catch {
      setResult(null);
    }
  };

  const shown = source === 'TEXT' ? (text ?? '') : versions.find((x) => x.id === source)?.expression;

  return (
    <Drawer open width={860} title={t('trial.title', { code: formula.code })} onClose={onClose} destroyOnHidden>
      <Typography.Paragraph type="secondary">{t('trial.hint')}</Typography.Paragraph>
      <Form<Values>
        form={form}
        layout="vertical"
        initialValues={{ source: text !== undefined ? 'TEXT' : versions[0]?.id, ignoreTimesheet: true }}
      >
        <Form.Item name="source" label={t('trial.source')} rules={[{ required: true }]}>
          <Radio.Group>
            {text !== undefined ? <Radio value="TEXT">{t('trial.sourceText')}</Radio> : null}
            {versions.map((v) => (
              <Radio key={v.id} value={v.id}>
                {t('trial.sourceVersion', { no: v.versionNo })}
              </Radio>
            ))}
          </Radio.Group>
        </Form.Item>
        {shown ? <YflCode text={shown} style={{ marginBottom: 16 }} /> : null}
        <Space wrap align="start">
          <Form.Item name="payGroupId" label={t('trial.payGroup')} style={{ minWidth: 220 }}>
            <PayGroupPicker onChange={() => form.setFieldValue('payPeriodId', undefined)} />
          </Form.Item>
          <Form.Item name="payPeriodId" label={t('trial.period')} rules={[{ required: true }]} style={{ minWidth: 200 }}>
            <PayPeriodSelect payGroupId={payGroupId} />
          </Form.Item>
          <Form.Item name="employmentId" label={t('trial.employee')} rules={[{ required: true }]} style={{ minWidth: 280 }}>
            <EmployeeSelect />
          </Form.Item>
        </Space>
        <Form.Item name="ignoreTimesheet" valuePropName="checked">
          <Checkbox>{t('trial.ignoreTimesheet')}</Checkbox>
        </Form.Item>
        <Button type="primary" icon={<ExperimentOutlined />} loading={trial.isPending} onClick={run}>
          {t('trial.run')}
        </Button>
      </Form>
      {trial.error ? <ProblemAlert error={trial.error} style={{ marginTop: 16 }} /> : null}
      {result ? <TrialResult result={result} /> : null}
    </Drawer>
  );
}

export function TrialResult({ result }: { result: Trial }) {
  const { t, i18n } = useTranslation(FORMULA_IDE_NS);
  const en = i18n.language.startsWith('en');
  if (!result.ok) {
    return (
      <div style={{ marginTop: 16 }}>
        <Alert type="error" showIcon message={t('trial.invalid')} style={{ marginBottom: 8 }} />
        <ul data-testid="trial-errors" style={{ margin: 0, paddingLeft: 20 }}>
          {result.errors.map((d, i) => (
            <li key={i}>
              {d.line}:{d.column} – {en ? d.messageEn : d.messageVi} <code>{d.code}</code>
            </li>
          ))}
        </ul>
      </div>
    );
  }
  return (
    <div style={{ marginTop: 16 }}>
      <DescriptionList
        items={[
          { label: t('trial.value'), value: <strong data-testid="trial-value">{show(result.value)}</strong> },
          { label: t('trial.employee'), value: `${result.employeeNo} – ${result.fullName}` },
          { label: t('trial.period'), value: `${result.periodStart} → ${result.periodEnd}` },
        ]}
      />
      {result.multiSegment ? (
        <Alert
          type="info"
          showIcon
          data-testid="trial-multi-segment"
          style={{ marginTop: 8 }}
          message={t('trial.multiSegment', { count: result.segments ?? 2 })}
        />
      ) : null}
      {result.evaluationError ? (
        <Alert type="warning" showIcon style={{ marginTop: 8 }} message={t('trial.evaluationError', { message: result.evaluationError })} />
      ) : null}
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('trial.reads')}
      </Typography.Title>
      <Table<TrialRead>
        size="small"
        pagination={false}
        rowKey={(r) => `${r.kind}:${r.code}`}
        dataSource={result.reads}
        locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} /> }}
        columns={[
          { title: t('trial.kind'), dataIndex: 'kind', render: (k: string) => t(`readKind.${k}`, { defaultValue: k }) },
          { title: t('trial.code'), dataIndex: 'code', render: (c: string) => <code>{c}</code> },
          { title: t('trial.readValue'), dataIndex: 'value', align: 'right', render: (v: unknown) => show(v) },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('trial.effect')}
      </Typography.Title>
      {result.components.length === 0 ? (
        <Typography.Text type="secondary">{t('trial.notUsed')}</Typography.Text>
      ) : (
        <Table
          size="small"
          pagination={false}
          rowKey="code"
          dataSource={result.components}
          columns={[
            { title: t('trial.code'), dataIndex: 'code', render: (c: string, r) => `${c} – ${r.name}` },
            { title: t('trial.before'), dataIndex: 'before', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('trial.after'), dataIndex: 'after', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('trial.diff'), key: 'diff', align: 'right', render: (_, r) => formatMoney(r.after - r.before) },
          ]}
        />
      )}
      {result.before && result.after ? (
        <>
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {t('trial.totals')}
          </Typography.Title>
          <Table
            size="small"
            pagination={false}
            rowKey="key"
            dataSource={(['gross', 'pit', 'net'] as const).map((k) => ({ key: k, before: result.before![k], after: result.after![k] }))}
            columns={[
              { title: '', dataIndex: 'key', render: (k: string) => t(`trial.${k}`) },
              { title: t('trial.before'), dataIndex: 'before', align: 'right', render: (v: number) => formatMoney(v) },
              { title: t('trial.after'), dataIndex: 'after', align: 'right', render: (v: number) => formatMoney(v) },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}
