import { useState } from 'react';
import { Alert, Button, Select, Space, Table, Tabs, Tag } from 'antd';
import { EditOutlined, ImportOutlined, PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { EmployeeSelect, PAY_NS, PeriodBar, usePeriodChoice, type PayPeriodLookup } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { IMPORT_TYPE, INPUT_STATUSES, type InputBatch, type VariableInput } from './api';
import { useBatches, useCancelInput, useInputs, useRollBack } from './queries';
import { ChangeInputModal, EnterInputsDrawer } from './forms';
import { INPUTS_NS } from './i18n';

const STATUS_COLOURS: Record<string, string> = {
  ACTIVE: 'green',
  CONSUMED: 'blue',
  CANCELLED: 'default',
  APPLIED: 'green',
  ROLLED_BACK: 'default',
  LOCKED: 'orange',
  DRAFT: 'default',
  VALIDATED: 'blue',
};

function InputStatus({ status }: { status: string }) {
  const { t } = useTranslation(INPUTS_NS);
  return <Tag color={STATUS_COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

const num = (v?: number | null) => (v == null ? null : formatMoney(v));

/** Variable inputs of a pay period (BR-PAY-010, US-PAY-020): manual batches, Excel import, change / cancel, rollback. */
export function InputsPage() {
  const { t: ti } = useTranslation(INPUTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [choice, setChoice] = usePeriodChoice();
  const [entering, setEntering] = useState(false);
  const period = choice.period;

  return (
    <div>
      <PageHeader
        title={ti('title')}
        subTitle={ti('subTitle')}
        extra={
          <PermissionGate anyOf={P.INPUT_UPDATE}>
            <Space>
              <Link to="/core/imports">
                <Button icon={<ImportOutlined />} title={ti('importHint', { type: IMPORT_TYPE })}>
                  {ti('import')}
                </Button>
              </Link>
              <Button type="primary" icon={<PlusOutlined />} disabled={!period} onClick={() => setEntering(true)}>
                {ti('enter.button')}
              </Button>
            </Space>
          </PermissionGate>
        }
      >
        <PeriodBar value={choice} onChange={setChoice} />
      </PageHeader>
      {choice.loaded && !choice.periodId ? <Alert type="info" showIcon message={tp('period.noPeriods')} /> : null}
      {period ? (
        <>
          {period.status !== 'OPEN' ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={ti('locked', { status: tp(`status.${period.status}`, { defaultValue: period.status }) })} /> : null}
          <Tabs
            destroyInactiveTabPane
            items={[
              { key: 'inputs', label: ti('tab.inputs'), children: <InputsTab period={period} /> },
              { key: 'batches', label: ti('tab.batches'), children: <BatchesTab period={period} /> },
            ]}
          />
          {entering ? <EnterInputsDrawer period={period} onClose={() => setEntering(false)} /> : null}
        </>
      ) : null}
    </div>
  );
}

function InputsTab({ period }: { period: PayPeriodLookup }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INPUTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.INPUT_UPDATE);
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [editing, setEditing] = useState<VariableInput | null>(null);
  const list = useInputs(period.id, { status, employmentId });
  const cancel = useCancelInput();
  const rows = list.data ?? [];
  const total = rows.filter((r) => r.status !== 'CANCELLED').reduce((s, r) => s + (r.value ?? 0), 0);

  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <Select
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          allowClear
          style={{ width: 160 }}
          value={status}
          onChange={setStatus}
          options={INPUT_STATUSES.map((s) => ({ value: s, label: ti(`status.${s}`) }))}
        />
        <EmployeeSelect aria-label={ti('field.employee')} placeholder={ti('field.employee')} style={{ width: 320 }} value={employmentId} onChange={setEmploymentId} />
      </Space>
      <DataTable<VariableInput>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: ti('empty') }}
        summary={
          rows.length > 0
            ? () => (
                <Table.Summary.Row>
                  <Table.Summary.Cell index={0} colSpan={6}>
                    {ti('total', { count: rows.length })}
                  </Table.Summary.Cell>
                  <Table.Summary.Cell index={6} align="right">
                    <b>{formatMoney(total)}</b>
                  </Table.Summary.Cell>
                  <Table.Summary.Cell index={7} colSpan={5} />
                </Table.Summary.Row>
              )
            : undefined
        }
        columns={[
          { title: ti('field.employeeNo'), dataIndex: 'employeeNo', width: 110 },
          { title: ti('field.fullName'), dataIndex: 'fullName' },
          { title: ti('field.component'), key: 'c', render: (_, r) => <span title={r.componentName}><code>{r.componentCode}</code> {r.componentName}</span> },
          { title: ti('field.qty'), dataIndex: 'qty', align: 'right', render: num },
          { title: ti('field.rate'), dataIndex: 'rate', align: 'right', render: num },
          { title: ti('field.amount'), dataIndex: 'amount', align: 'right', render: num },
          { title: ti('field.value'), dataIndex: 'value', align: 'right', render: (v?: number | null) => <b>{num(v)}</b> },
          { title: ti('field.effectiveDate'), dataIndex: 'effectiveDate', render: (d?: string | null) => (d ? formatDate(d) : null) },
          { title: ti('field.targetRunType'), dataIndex: 'targetRunType', render: (r: string) => tp(`runType.${r}`, { defaultValue: r }) },
          { title: ti('field.source'), dataIndex: 'sourceType', render: (s: string) => ti(`source.${s}`, { defaultValue: s }) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <InputStatus status={s} /> },
          {
            key: 'actions',
            width: 110,
            render: (_, r) =>
              canUpdate && r.status === 'ACTIVE' ? (
                <Space size={0}>
                  <Button type="link" size="small" icon={<EditOutlined />} aria-label={t('action.edit')} onClick={() => setEditing(r)} />
                  <ConfirmButton
                    type="link"
                    size="small"
                    danger
                    title={ti('cancelConfirm')}
                    onConfirm={async () => {
                      try {
                        await cancel.mutateAsync({ id: r.id, version: r.version });
                        fb.done(ti('cancelled'));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {ti('cancel')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
      />
      {editing ? <ChangeInputModal input={editing} period={period} onClose={() => setEditing(null)} /> : null}
    </>
  );
}

function BatchesTab({ period }: { period: PayPeriodLookup }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INPUTS_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.INPUT_UPDATE);
  const list = useBatches(period.id);
  const rollBack = useRollBack();

  return (
    <DataTable<InputBatch>
      data={list.data}
      isLoading={list.isLoading}
      error={list.error}
      locale={{ emptyText: ti('batch.empty') }}
      expandable={{
        rowExpandable: (b) => (b.rows?.length ?? 0) > 0,
        expandedRowRender: (b) => (
          <Table<VariableInput>
            size="small"
            rowKey="id"
            pagination={false}
            dataSource={b.rows ?? []}
            columns={[
              { title: ti('field.employeeNo'), dataIndex: 'employeeNo' },
              { title: ti('field.fullName'), dataIndex: 'fullName' },
              { title: ti('field.component'), dataIndex: 'componentCode', render: (c: string) => <code>{c}</code> },
              { title: ti('field.value'), dataIndex: 'value', align: 'right', render: num },
              { title: t('field.status'), dataIndex: 'status', render: (s: string) => <InputStatus status={s} /> },
            ]}
          />
        ),
      }}
      columns={[
        { title: ti('field.source'), dataIndex: 'source', render: (s: string) => ti(`source.${s}`, { defaultValue: s }) },
        { title: ti('batch.rows'), dataIndex: 'rowCount', align: 'right' },
        { title: ti('batch.appliedAt'), dataIndex: 'appliedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
        { title: ti('batch.rolledBackAt'), dataIndex: 'rolledBackAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
        { title: t('field.status'), dataIndex: 'status', render: (s: string) => <InputStatus status={s} /> },
        {
          key: 'actions',
          render: (_, b) =>
            canUpdate && b.status === 'APPLIED' ? (
              <ConfirmButton
                size="small"
                danger
                title={ti('batch.rollBackConfirm', { count: b.rowCount })}
                onConfirm={async () => {
                  try {
                    await rollBack.mutateAsync({ id: b.id, version: b.version });
                    fb.done(ti('batch.rolledBack'));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {ti('batch.rollBack')}
              </ConfirmButton>
            ) : null,
        },
      ]}
    />
  );
}
