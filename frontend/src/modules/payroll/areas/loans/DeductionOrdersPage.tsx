import { useState } from 'react';
import { Alert, Button, Drawer, Select, Space, Table } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { EmployeeSelect, LegalEntitySelect, runMonth, useLegalEntities } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { ORDER_STATUSES, type DeductionOrder, type OrderAction, type Recovery } from './api';
import { useOrder, useOrderAction, useOrders } from './queries';
import { OrderDrawer } from './forms';
import { LoanStatusTag } from './components';
import { LOANS_NS } from './i18n';

const terms = (o: DeductionOrder, perMonth: string) =>
  o.amountType === 'PERCENT' ? `${o.pct ?? ''}%${o.capPct ? ` (≤ ${o.capPct}%)` : ''}` : `${formatMoney(o.amount ?? 0)} ${perMonth}`;

/** Deduction orders (US-PAY-091/092): court orders, damage compensation and other deductions from the net pay. */
export function DeductionOrdersPage() {
  const { t } = useTranslation(LOANS_NS);
  const les = useLegalEntities();
  const [picked, setPicked] = useState<UUID | null | undefined>();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [editing, setEditing] = useState<{ order?: DeductionOrder } | null>(null);
  const [open, setOpen] = useState<UUID | null>(null);
  const legalEntityId = picked === undefined ? les.data?.[0]?.id : (picked ?? undefined);
  const list = useOrders({ legalEntityId, employmentId, status });

  return (
    <div>
      <PageHeader
        title={t('orders.title')}
        subTitle={t('orders.subTitle')}
        extra={
          <PermissionGate anyOf={P.DEDUCTION_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing({})}>
              {t('order.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 260 }} value={legalEntityId} onChange={(v) => setPicked(v ?? null)} />
          <EmployeeSelect aria-label={t('field.employee')} legalEntityId={legalEntityId} style={{ width: 280 }} value={employmentId} onChange={setEmploymentId} />
          <Select
            aria-label={t('field.status')}
            placeholder={t('field.status')}
            allowClear
            style={{ width: 160 }}
            value={status}
            onChange={setStatus}
            options={ORDER_STATUSES.map((s) => ({ value: s, label: t(`orderStatus.${s}`) }))}
          />
        </Space>
      </PageHeader>
      {!legalEntityId && !employmentId ? <Alert type="info" showIcon message={t('pickFilter')} /> : null}
      {legalEntityId || employmentId ? (
        <DataTable<DeductionOrder>
          data={list.data}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('orders.empty') }}
          onRow={(o) => ({ onClick: () => setOpen(o.id), style: { cursor: 'pointer' } })}
          columns={[
            { title: t('field.employee'), key: 'emp', render: (_, o) => `${o.employeeNo ?? ''} – ${o.fullName ?? ''}` },
            { title: t('field.orderType'), dataIndex: 'orderType', render: (x: string) => t(`orderType.${x}`, { defaultValue: x }) },
            { title: t('field.component'), dataIndex: 'componentCode', render: (c: string) => <code>{c}</code> },
            { title: t('field.terms'), key: 'terms', render: (_, o) => terms(o, t('order.perMonth')) },
            { title: t('field.recovered'), key: 'rec', align: 'right', render: (_, o) => `${formatMoney(o.recoveredAmount)}${o.totalAmount ? ` / ${formatMoney(o.totalAmount)}` : ''}` },
            { title: t('field.priority'), dataIndex: 'priority', align: 'right' },
            { title: t('field.months'), key: 'months', render: (_, o) => `${runMonth(o.fromMonth)} – ${o.toMonth ? runMonth(o.toMonth) : '…'}` },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <LoanStatusTag status={s} kind="orderStatus" /> },
          ]}
        />
      ) : null}
      {editing ? <OrderDrawer order={editing.order} legalEntityId={legalEntityId} onClose={() => setEditing(null)} /> : null}
      {open ? (
        <OrderDetail
          id={open}
          onClose={() => setOpen(null)}
          onEdit={(o) => {
            setOpen(null);
            setEditing({ order: o });
          }}
        />
      ) : null}
    </div>
  );
}

function OrderDetail({ id, onClose, onEdit }: { id: UUID; onClose: () => void; onEdit: (o: DeductionOrder) => void }) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const q = useOrder(id);
  const act = useOrderAction();
  const canUpdate = usePermission(P.DEDUCTION_UPDATE);
  const o = q.data?.order;
  const live = o && (o.status === 'ACTIVE' || o.status === 'PAUSED');

  const run = (action: OrderAction) => async () => {
    if (!o) return;
    try {
      await act.mutateAsync({ id, action, version: o.version });
      fb.done(t(`order.${action}Done`));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Drawer
      open
      width={860}
      onClose={onClose}
      title={o ? `${t(`orderType.${o.orderType}`, { defaultValue: o.orderType })} · ${o.employeeNo ?? ''} – ${o.fullName ?? ''}` : t('orders.title')}
      extra={
        o && canUpdate && live ? (
          <Space>
            <Button icon={<EditOutlined />} onClick={() => onEdit(o)}>
              {t('order.edit')}
            </Button>
            {o.status === 'ACTIVE' ? (
              <ConfirmButton title={t('order.PAUSEConfirm')} onConfirm={run('PAUSE')}>
                {t('order.PAUSE')}
              </ConfirmButton>
            ) : (
              <ConfirmButton title={t('order.RESUMEConfirm')} onConfirm={run('RESUME')}>
                {t('order.RESUME')}
              </ConfirmButton>
            )}
            <ConfirmButton danger title={t('order.CANCELConfirm')} onConfirm={run('CANCEL')}>
              {t('order.CANCEL')}
            </ConfirmButton>
          </Space>
        ) : null
      }
    >
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {o ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.status'), value: <LoanStatusTag status={o.status} kind="orderStatus" /> },
              { label: t('field.component'), value: `${o.componentCode}${o.componentName ? ` – ${o.componentName}` : ''}` },
              { label: t('field.terms'), value: terms(o, t('order.perMonth')) },
              { label: t('field.totalAmount'), value: o.totalAmount ? formatMoney(o.totalAmount) : null, hideEmpty: true },
              { label: t('field.recovered'), value: formatMoney(o.recoveredAmount) },
              { label: t('field.carried'), value: o.carriedAmount ? formatMoney(o.carriedAmount) : null, hideEmpty: true },
              { label: t('field.priority'), value: o.priority },
              { label: t('field.months'), value: `${runMonth(o.fromMonth)} – ${o.toMonth ? runMonth(o.toMonth) : '…'}` },
              { label: t('field.source'), value: t(`source.${o.sourceType}`, { defaultValue: o.sourceType }) },
              { label: t('field.referenceNo'), value: o.referenceNo, hideEmpty: true },
              { label: t('field.note'), value: o.note, hideEmpty: true },
            ]}
          />
          <Table<Recovery>
            size="small"
            rowKey="id"
            pagination={false}
            title={() => t('order.recoveries')}
            dataSource={q.data?.recoveries ?? []}
            locale={{ emptyText: t('order.noRecoveries') }}
            columns={[
              { title: t('field.month'), dataIndex: 'periodMonth', render: (d: string) => runMonth(d) },
              { title: t('field.due'), dataIndex: 'due', align: 'right', render: (v: number) => formatMoney(v) },
              { title: t('field.recovered'), dataIndex: 'recovered', align: 'right', render: (v: number) => formatMoney(v) },
              { title: t('field.carried'), dataIndex: 'carried', align: 'right', render: (v: number) => formatMoney(v) },
              { title: t('field.reason'), dataIndex: 'reason' },
              { title: '', dataIndex: 'reversed', render: (r: boolean) => (r ? t('order.reversed') : '') },
            ]}
          />
        </>
      ) : null}
    </Drawer>
  );
}
