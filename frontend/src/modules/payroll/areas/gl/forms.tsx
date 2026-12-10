import { Button, Col, DatePicker, Form, Input, InputNumber, Modal, Row, Select, Space } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { fromExclusiveEnd, iso, LegalEntitySelect, PAY_NS, PayComponentSelect, toExclusiveEnd } from '../../common';
import { useComponentName } from './components';
import { CHARTS, COST_CATEGORIES, LINE_KINDS, SEGMENTS, SIDES, type GlMapping, type Journal } from './api';
import { usePreviewJournal, useSaveMapping } from './queries';
import { GL_NS } from './i18n';

interface MappingValues {
  legalEntityId?: UUID;
  componentCode: string;
  costCategory: string;
  chartOfAccounts: string;
  debitAccount: string;
  creditAccount: string;
  cost_centre: string;
  org_unit: string;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
}

const ACCOUNT = /^[A-Za-z0-9._-]{1,30}$/;

/** Creates or changes a GL mapping (end-dating included: set the last day). */
export function MappingDrawer({ mapping, onClose }: { mapping?: GlMapping; onClose: () => void }) {
  const { t } = useTranslation(GL_NS);
  const componentName = useComponentName();
  const { t: tc } = useTranslation();
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<MappingValues>();
  const save = useSaveMapping();

  const submit = async () => {
    let v: MappingValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: mapping?.id,
        body: {
          legalEntityId: v.legalEntityId ?? null,
          componentCode: v.componentCode,
          costCategory: v.costCategory,
          chartOfAccounts: v.chartOfAccounts,
          debitAccount: v.debitAccount.trim(),
          creditAccount: v.creditAccount.trim(),
          segmentRules: { cost_centre: v.cost_centre, org_unit: v.org_unit },
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          version: mapping?.version ?? null,
        },
      });
      if (mapping) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  const accountRule = { pattern: ACCOUNT, message: t('mapping.accountInvalid') };

  return (
    <FormDrawer
      open
      width={640}
      onClose={onClose}
      title={mapping ? t('mapping.editTitle', { code: componentName(mapping.componentCode) }) : t('mapping.createTitle')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<MappingValues>
        form={form}
        layout="vertical"
        initialValues={
          mapping
            ? {
                legalEntityId: mapping.legalEntityId ?? undefined,
                componentCode: mapping.componentCode,
                costCategory: mapping.costCategory,
                chartOfAccounts: mapping.chartOfAccounts,
                debitAccount: mapping.debitAccount,
                creditAccount: mapping.creditAccount,
                cost_centre: mapping.segmentRules.cost_centre ?? 'DEBIT',
                org_unit: mapping.segmentRules.org_unit ?? 'NONE',
                validFrom: dayjs(mapping.validFrom),
                lastDay: fromExclusiveEnd(mapping.validTo),
              }
            : { costCategory: 'ANY', chartOfAccounts: 'TT200', cost_centre: 'DEBIT', org_unit: 'NONE', validFrom: dayjs().startOf('month') }
        }
      >
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} extra={t('mapping.allEntitiesHint')}>
          <LegalEntitySelect placeholder={t('mapping.allEntities')} disabled={!!mapping} />
        </Form.Item>
        <Row gutter={16}>
          <Col xs={24} md={14}>
            <Form.Item name="componentCode" label={t('field.component')} rules={[{ required: true, message: t('mapping.componentRequired') }]}>
              <PayComponentSelect valueKind="code" disabled={!!mapping} />
            </Form.Item>
          </Col>
          <Col xs={24} md={10}>
            <Form.Item name="costCategory" label={t('field.costCategory')} rules={[{ required: true }]}>
              <Select disabled={!!mapping} options={COST_CATEGORIES.map((c) => ({ value: c, label: t(`costCategory.${c}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="chartOfAccounts" label={t('field.chart')} rules={[{ required: true }]}>
              <Select options={CHARTS.map((c) => ({ value: c, label: t(`chart.${c}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={12} md={8}>
            <Form.Item name="debitAccount" label={t('field.debitAccount')} rules={[{ required: true, whitespace: true, message: t('mapping.accountRequired') }, accountRule]}>
              <Input placeholder="642" />
            </Form.Item>
          </Col>
          <Col xs={12} md={8}>
            <Form.Item
              name="creditAccount"
              label={t('field.creditAccount')}
              dependencies={['debitAccount']}
              rules={[
                { required: true, whitespace: true, message: t('mapping.accountRequired') },
                accountRule,
                ({ getFieldValue }) => ({
                  validator: (_, v: string) =>
                    v && v.trim() === String(getFieldValue('debitAccount') ?? '').trim() ? Promise.reject(new Error(t('mapping.sameAccount'))) : Promise.resolve(),
                }),
              ]}
            >
              <Input placeholder="334" />
            </Form.Item>
          </Col>
          {SEGMENTS.map((s) => (
            <Col key={s} xs={12}>
              <Form.Item name={s} label={t(`segment.${s}`)}>
                <Select options={SIDES.map((x) => ({ value: x, label: t(`side.${x}`) }))} />
              </Form.Item>
            </Col>
          ))}
          <Col xs={12}>
            <Form.Item name="validFrom" label={tc('field.validFrom')} rules={[{ required: true, message: tp('common.validFromRequired') }]}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={12}>
            <Form.Item name="lastDay" label={tp('common.lastDay')} extra={tp('common.lastDayHint')}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
      </Form>
    </FormDrawer>
  );
}

interface PreviewValues {
  legalEntityId: UUID;
  postingDate?: Dayjs;
  lines: { componentCode: string; kind: string; amount: number; costCategory?: string }[];
}

/** Sample result lines → the journal the legal entity's mappings would post (nothing is stored). */
export function PreviewForm({ onResult }: { onResult: (j: Journal | null) => void }) {
  const { t } = useTranslation(GL_NS);
  const [form] = Form.useForm<PreviewValues>();
  const preview = usePreviewJournal();

  const submit = async () => {
    let v: PreviewValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      onResult(
        await preview.mutateAsync({
          legalEntityId: v.legalEntityId,
          postingDate: iso(v.postingDate),
          lines: v.lines.map((l) => ({ componentCode: l.componentCode, kind: l.kind, amount: l.amount, costCategory: l.costCategory === 'ANY' ? null : (l.costCategory ?? null) })),
        }),
      );
    } catch {
      onResult(null);
    }
  };

  return (
    <Form<PreviewValues>
      form={form}
      layout="vertical"
      initialValues={{ postingDate: dayjs().endOf('month'), lines: [{ componentCode: undefined, kind: 'EARNING', amount: undefined }] }}
    >
      <Row gutter={16}>
        <Col xs={24} md={12}>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: t('preview.legalEntityRequired') }]}>
            <LegalEntitySelect />
          </Form.Item>
        </Col>
        <Col xs={24} md={6}>
          <Form.Item name="postingDate" label={t('field.postingDate')}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        </Col>
      </Row>
      <Form.List name="lines">
        {(fields, { add, remove }) => (
          <>
            {fields.map((f) => (
              <Space key={f.key} align="start" wrap style={{ display: 'flex' }}>
                <Form.Item name={[f.name, 'componentCode']} rules={[{ required: true, message: t('mapping.componentRequired') }]}>
                  <PayComponentSelect aria-label={t('field.component')} placeholder={t('field.component')} valueKind="code" style={{ width: 260 }} />
                </Form.Item>
                <Form.Item name={[f.name, 'kind']} rules={[{ required: true }]}>
                  <Select aria-label={t('field.kind')} style={{ width: 210 }} options={LINE_KINDS.map((k) => ({ value: k, label: t(`kind.${k}`) }))} />
                </Form.Item>
                <Form.Item name={[f.name, 'costCategory']}>
                  <Select aria-label={t('field.costCategory')} placeholder={t('field.costCategory')} allowClear style={{ width: 190 }} options={COST_CATEGORIES.map((c) => ({ value: c, label: t(`costCategory.${c}`) }))} />
                </Form.Item>
                <Form.Item name={[f.name, 'amount']} rules={[{ required: true, message: t('preview.amountRequired') }]}>
                  <InputNumber<number> aria-label={t('field.amount')} placeholder={t('field.amount')} style={{ width: 170 }} />
                </Form.Item>
                {fields.length > 1 ? <Button icon={<DeleteOutlined />} aria-label={t('preview.removeLine')} onClick={() => remove(f.name)} /> : null}
              </Space>
            ))}
            <Space>
              <Button icon={<PlusOutlined />} onClick={() => add({ kind: 'EARNING' })}>
                {t('preview.addLine')}
              </Button>
              <Button type="primary" loading={preview.isPending} onClick={() => void submit()}>
                {t('preview.run')}
              </Button>
            </Space>
          </>
        )}
      </Form.List>
      {preview.error ? <ProblemAlert error={preview.error} style={{ marginTop: 12 }} /> : null}
    </Form>
  );
}

/** Asks for the posting date before generating the journal of a run. */
export function GenerateJournalModal({ defaultDate, onSubmit, onClose }: { defaultDate?: Dayjs; onSubmit: (d: Dayjs | null) => Promise<unknown>; onClose: () => void }) {
  const { t } = useTranslation(GL_NS);
  const { t: tc } = useTranslation();
  const [form] = Form.useForm<{ postingDate?: Dayjs }>();
  return (
    <Modal
      open
      title={t('journal.generateTitle')}
      okText={t('journal.generate')}
      cancelText={tc('action.cancel')}
      onCancel={onClose}
      onOk={async () => {
        const v = form.getFieldsValue();
        try {
          await onSubmit(v.postingDate ?? null);
          onClose();
        } catch {
          // feedback shown by the caller
        }
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ postingDate: defaultDate }}>
        <Form.Item name="postingDate" label={t('field.postingDate')} extra={t('journal.postingDateHint')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
