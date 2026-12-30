import { useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Space } from 'antd';
import { PlusOutlined, ImportOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { ISO_DATE } from '@/shared/format';
import { EmployeeSelect, LegalEntityName, LegalEntitySelect, StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { statutory2Api as api, type PriorIncome } from './api';
import { usePriorIncomes, useS2Mutation } from './queries';
import { money, monthLabel, ReasonModal, S2Tag } from './components';
import { S2_NS } from './i18n';

interface ExternalForm {
  employmentId: UUID;
  sourceEmployerName: string;
  sourceEmployerMst?: string;
  months: [Dayjs, Dayjs];
  taxable: number;
  insurance?: number;
  otherDeductions?: number;
  pitWithheld?: number;
  certificateRef?: string;
  note?: string;
}

interface PullForm {
  employmentId: UUID;
  sourceLegalEntityId: UUID;
  note?: string;
}

const month = (d: Dayjs) => d.startOf('month').format(ISO_DATE) as ISODate;

/** Income of a previous employer in the tax year, counted by the PIT finalisation (BR-PAY-063). */
export function PriorIncomePage() {
  const { t } = useTranslation(S2_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const list = usePriorIncomes(choice.legalEntityId, choice.year);
  const create = useS2Mutation(api.priorIncomeCreate);
  const pull = useS2Mutation(api.priorIncomePull);
  const cancel = useS2Mutation(api.priorIncomeCancel);
  const [mode, setMode] = useState<'external' | 'pull' | null>(null);
  const [cancelling, setCancelling] = useState<PriorIncome | null>(null);
  const [ext] = Form.useForm<ExternalForm>();
  const [grp] = Form.useForm<PullForm>();

  const submit = () =>
    mode === 'external'
      ? ext.validateFields().then((v) =>
          create.mutateAsync({
            employmentId: v.employmentId,
            taxYear: choice.year,
            sourceEmployerName: v.sourceEmployerName.trim(),
            sourceEmployerMst: v.sourceEmployerMst?.trim() || null,
            fromMonth: month(v.months[0]),
            toMonth: month(v.months[1]),
            taxable: v.taxable,
            insurance: v.insurance ?? 0,
            otherDeductions: v.otherDeductions ?? 0,
            pitWithheld: v.pitWithheld ?? 0,
            certificateRef: v.certificateRef?.trim() || null,
            note: v.note?.trim() || null,
          }),
        )
      : grp.validateFields().then((v) =>
          pull.mutateAsync({ employmentId: v.employmentId, taxYear: choice.year, sourceLegalEntityId: v.sourceLegalEntityId, note: v.note?.trim() || null }),
        );

  return (
    <div>
      <PageHeader
        title={t('prior.title')}
        subTitle={t('prior.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIT_PRIOR_INCOME}>
            <Space>
              <Button icon={<ImportOutlined />} disabled={!choice.legalEntityId} onClick={() => setMode('pull')}>{t('prior.pull')}</Button>
              <Button type="primary" icon={<PlusOutlined />} disabled={!choice.legalEntityId} onClick={() => setMode('external')}>{t('prior.addExternal')}</Button>
            </Space>
          </PermissionGate>
        }
      >
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      <DataTable<PriorIncome>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('prior.empty') }}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, p) => `${p.employeeNo ?? ''} ${p.fullName ?? ''}`.trim() },
          { title: t('field.sourceKind'), dataIndex: 'sourceKind', render: (k: string) => t(`sourceKind.${k}`, { defaultValue: k }) },
          {
            title: t('field.sourceEmployer'),
            key: 'src',
            render: (_, p) => (p.sourceLegalEntityId ? <LegalEntityName id={p.sourceLegalEntityId} /> : `${p.sourceEmployerName ?? ''}${p.sourceEmployerMst ? ` (${p.sourceEmployerMst})` : ''}`),
          },
          { title: t('field.months'), key: 'months', render: (_, p) => `${monthLabel(p.fromMonth)} – ${monthLabel(p.toMonth)}` },
          { title: t('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
          { title: t('field.insurance'), dataIndex: 'insurance', align: 'right', render: money },
          { title: t('field.pitWithheld'), dataIndex: 'pitWithheld', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
          {
            title: '',
            key: 'actions',
            render: (_, p) =>
              p.status === 'ACTIVE' ? (
                <PermissionGate anyOf={P.PIT_PRIOR_INCOME}>
                  <Button size="small" danger onClick={() => setCancelling(p)}>{t('action.cancel')}</Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <Modal
        title={mode === 'pull' ? t('prior.pull') : t('prior.addExternal')}
        open={!!mode}
        onCancel={() => setMode(null)}
        okText={t('action.save')}
        confirmLoading={create.isPending || pull.isPending}
        onOk={() => void submit().then(() => { setMode(null); fb.saved(); }).catch(() => undefined)}
        destroyOnHidden
      >
        {(mode === 'pull' ? pull.error : create.error) ? <ProblemAlert error={mode === 'pull' ? pull.error : create.error} style={{ marginBottom: 12 }} /> : null}
        {mode === 'pull' ? (
          <Form form={grp} layout="vertical" preserve={false}>
            <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
              <EmployeeSelect legalEntityId={choice.legalEntityId} />
            </Form.Item>
            <Form.Item name="sourceLegalEntityId" label={t('field.sourceLegalEntity')} rules={[{ required: true }]}>
              <LegalEntitySelect />
            </Form.Item>
            <Form.Item name="note" label={t('field.note')}>
              <Input.TextArea rows={2} />
            </Form.Item>
          </Form>
        ) : (
          <Form form={ext} layout="vertical" preserve={false}>
            <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]}>
              <EmployeeSelect legalEntityId={choice.legalEntityId} />
            </Form.Item>
            <Form.Item name="sourceEmployerName" label={t('field.sourceEmployer')} rules={[{ required: true, whitespace: true }]}>
              <Input />
            </Form.Item>
            <Form.Item name="sourceEmployerMst" label={t('field.sourceEmployerMst')}>
              <Input />
            </Form.Item>
            <Form.Item name="months" label={t('field.months')} rules={[{ required: true }]}>
              <DatePicker.RangePicker picker="month" format="MM/YYYY" style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="taxable" label={t('field.taxable')} rules={[{ required: true }]}>
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="insurance" label={t('field.insurance')}>
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="otherDeductions" label={t('field.otherDeductions')}>
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="pitWithheld" label={t('field.pitWithheld')}>
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="certificateRef" label={t('field.certificateRef')}>
              <Input />
            </Form.Item>
            <Form.Item name="note" label={t('field.note')}>
              <Input.TextArea rows={2} />
            </Form.Item>
          </Form>
        )}
      </Modal>
      <ReasonModal title={t('prior.cancel')} open={!!cancelling} error={cancel.error} submitting={cancel.isPending}
        onClose={() => setCancelling(null)}
        onSubmit={(reason) => cancelling && cancel.mutateAsync({ id: cancelling.id, reason, version: cancelling.version }).then(() => setCancelling(null))} />
    </div>
  );
}
