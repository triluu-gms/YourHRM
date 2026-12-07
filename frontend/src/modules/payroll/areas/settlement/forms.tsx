import { Alert, Button, Col, DatePicker, Form, Input, InputNumber, Modal, Radio, Row, Select, Space } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { clean, EmployeeSelect, iso } from '../../common';
import { INITIATED_BY, MANUAL_ITEMS, PERIOD_KINDS, SEVERANCE_KINDS, settlementApi, type Settlement } from './api';
import { useSettlementMutation } from './queries';
import { SETTLEMENT_NS } from './i18n';

interface OpenValues {
  employmentId: UUID;
  terminationDate: Dayjs;
  lastWorkingDate?: Dayjs | null;
  reasonCode?: string;
  initiatedBy?: string;
  noticeShortfallDays?: number | null;
}

/** Opens a final settlement by hand (People's separation events open them too). */
export function OpenSettlementDrawer({ onClose, onOpened }: { onClose: () => void; onOpened: (s: Settlement) => void }) {
  const { t } = useTranslation(SETTLEMENT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<OpenValues>();
  const m = useSettlementMutation(settlementApi.open);
  const submit = async () => {
    let v: OpenValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const s = await m.mutateAsync({
        employmentId: v.employmentId,
        terminationDate: iso(v.terminationDate) as string,
        lastWorkingDate: iso(v.lastWorkingDate),
        reasonCode: clean(v.reasonCode),
        initiatedBy: v.initiatedBy ?? null,
        noticeShortfallDays: v.noticeShortfallDays ?? null,
      });
      fb.created();
      onOpened(s);
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('open.title')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('open.hint')} />
      <Form<OpenValues> form={form} layout="vertical">
        <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('open.employeeRequired') }]}>
          <EmployeeSelect />
        </Form.Item>
        <Form.Item name="terminationDate" label={t('field.terminationDate')} rules={[{ required: true, message: t('open.dateRequired') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="lastWorkingDate" label={t('field.lastWorkingDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="reasonCode" label={t('field.reasonCode')}>
          <Input placeholder="OTHER" />
        </Form.Item>
        <Form.Item name="initiatedBy" label={t('field.initiatedBy')}>
          <Radio.Group options={INITIATED_BY.map((x) => ({ value: x, label: t(`initiatedBy.${x}`) }))} />
        </Form.Item>
        <Form.Item name="noticeShortfallDays" label={t('field.noticeShortfallDays')} extra={t('open.shortfallHint')}>
          <InputNumber min={0} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

interface ItemRow {
  code: string;
  amount: number;
  note?: string;
}

/** Replaces the manual items of an OPEN / CALCULATED settlement (computed items stay). */
export function ItemsDrawer({ settlement, onClose }: { settlement: Settlement; onClose: () => void }) {
  const { t } = useTranslation(SETTLEMENT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ items: ItemRow[] }>();
  const m = useSettlementMutation((items: ItemRow[]) =>
    settlementApi.items(
      settlement.id,
      items.map((i) => ({ code: i.code, amount: i.amount, note: clean(i.note) })),
    ),
  );
  const manual = settlement.items.filter((i) => i.source === 'MANUAL');
  const submit = async () => {
    let v: { items?: ItemRow[] };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync(v.items ?? []);
      fb.saved();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer open width={760} onClose={onClose} title={t('items.title')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('items.hint')} />
      <Form form={form} layout="vertical" initialValues={{ items: manual.map((i) => ({ code: i.code, amount: i.amount, note: i.note ?? undefined })) }}>
        <Form.List name="items">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Row key={f.key} gutter={8} align="top">
                  <Col span={8}>
                    <Form.Item name={[f.name, 'code']} label={t('field.item')} rules={[{ required: true, message: t('items.codeRequired') }]}>
                      <Select options={Object.entries(MANUAL_ITEMS).map(([code, kind]) => ({ value: code, label: `${t(`item.${code}`, { defaultValue: code })} (${t(`kind.${kind}`)})` }))} />
                    </Form.Item>
                  </Col>
                  <Col span={6}>
                    <Form.Item
                      name={[f.name, 'amount']}
                      label={t('field.amount')}
                      rules={[
                        { required: true, message: t('items.amountRequired') },
                        { type: 'number', min: 1, message: t('items.amountRequired') },
                      ]}
                    >
                      <MoneyInput />
                    </Form.Item>
                  </Col>
                  <Col span={8}>
                    <Form.Item name={[f.name, 'note']} label={t('field.note')}>
                      <Input />
                    </Form.Item>
                  </Col>
                  <Col span={2}>
                    <Button aria-label={t('items.remove')} icon={<DeleteOutlined />} style={{ marginTop: 30 }} onClick={() => remove(f.name)} />
                  </Col>
                </Row>
              ))}
              <Button icon={<PlusOutlined />} onClick={() => add({ code: 'SETTLEMENT_OTHER_EARNING' })}>
                {t('items.add')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

interface PeriodRow {
  kind: string;
  range: [Dayjs, Dayjs];
}

/** Recomputes the severance / job-loss allowance (US-PAY-088), optionally with the kind and service periods given. */
export function SeveranceDrawer({ settlement, onClose }: { settlement: Settlement; onClose: () => void }) {
  const { t } = useTranslation(SETTLEMENT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ kind?: string; periods?: PeriodRow[] }>();
  const m = useSettlementMutation((v: { kind?: string; periods?: PeriodRow[] }) =>
    settlementApi.severance(settlement.id, {
      kind: v.kind ?? null,
      servicePeriods: v.periods && v.periods.length > 0 ? v.periods.map((p) => ({ kind: p.kind, from: iso(p.range[0]) as string, to: iso(p.range[1]) as string })) : null,
    }),
  );
  const submit = async () => {
    let v: { kind?: string; periods?: PeriodRow[] };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync(v);
      fb.done(t('severance.recomputed'));
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer open width={720} onClose={onClose} title={t('severance.title')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error} submitLabel={t('severance.recompute')}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('severance.hint')} />
      <Form form={form} layout="vertical" initialValues={{ kind: settlement.severanceKind ?? undefined, periods: [] }}>
        <Form.Item name="kind" label={t('field.severanceKind')}>
          <Select allowClear options={SEVERANCE_KINDS.map((k) => ({ value: k, label: t(`severanceKind.${k}`) }))} />
        </Form.Item>
        <Form.List name="periods">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} align="baseline" style={{ display: 'flex' }}>
                  <Form.Item name={[f.name, 'kind']} rules={[{ required: true }]}>
                    <Select style={{ width: 220 }} options={PERIOD_KINDS.map((k) => ({ value: k, label: t(`periodKind.${k}`) }))} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'range']} rules={[{ required: true, message: t('severance.rangeRequired') }]}>
                    <DatePicker.RangePicker format={DATE_FORMAT} />
                  </Form.Item>
                  <Button aria-label={t('items.remove')} icon={<DeleteOutlined />} onClick={() => remove(f.name)} />
                </Space>
              ))}
              <Button icon={<PlusOutlined />} onClick={() => add({ kind: 'WORKED', range: [dayjs().subtract(1, 'year'), dayjs()] })}>
                {t('severance.addPeriod')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

/** Generates the settlement statement in Vietnamese or English through Core's document service. */
export function StatementModal({ settlement, onClose }: { settlement: Settlement; onClose: () => void }) {
  const { t: tc } = useTranslation();
  const { t } = useTranslation(SETTLEMENT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ language: string }>();
  const m = useSettlementMutation((language: string) => settlementApi.statement(settlement.id, language));
  return (
    <Modal
      open
      title={t('statement.title')}
      okText={t('statement.generate')}
      cancelText={tc('action.cancel')}
      confirmLoading={m.isPending}
      onCancel={onClose}
      onOk={() =>
        void m.mutateAsync(form.getFieldValue('language') as string).then(
          () => {
            fb.done(t('statement.generated'));
            onClose();
          },
          () => undefined,
        )
      }
    >
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ language: settlement.statementLanguage ?? 'vi' }}>
        <Form.Item name="language" label={t('statement.language')}>
          <Radio.Group
            options={[
              { value: 'vi', label: 'Tiếng Việt' },
              { value: 'en', label: 'English' },
            ]}
          />
        </Form.Item>
      </Form>
    </Modal>
  );
}
