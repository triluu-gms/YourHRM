import { useState } from 'react';
import { Button, DatePicker, Input, Select, Space, Tabs, Tooltip } from 'antd';
import { PlusOutlined, WarningOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, ISO_DATE } from '@/shared/format';
import { LegalEntityName, LegalEntitySelect, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { casualApi, type CasualPayee, type CasualPayment } from './api';
import { useCasualPayees, useCasualPayments, usePitMutation } from './queries';
import { money, monthLabel, PitStatusTag, ResidencyTag } from './components';
import { PayeeDrawer, PaymentDrawer } from './forms';
import { PIT_NS } from './i18n';

/** Casual income (thu nhập vãng lai): payees and their payments with the PIT withheld (10% / 20% / 08/CK). */
export function CasualIncomePage() {
  const { t: tt } = useTranslation(PIT_NS);
  return (
    <div>
      <PageHeader title={tt('casual.title')} subTitle={tt('casual.subTitle')} />
      <Tabs
        items={[
          { key: 'payments', label: tt('casual.payments'), children: <PaymentsTab /> },
          { key: 'payees', label: tt('casual.payees'), children: <PayeesTab /> },
        ]}
      />
    </div>
  );
}

function PayeesTab() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const [name, setName] = useState('');
  const [status, setStatus] = useState<string | undefined>();
  const list = useCasualPayees({ name: name.trim() || undefined, status });
  const [editing, setEditing] = useState<CasualPayee | null | 'new'>(null);
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear placeholder={tt('casual.searchName')} style={{ width: 260 }} onSearch={setName} />
        <Select
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          allowClear
          style={{ width: 160 }}
          value={status}
          onChange={setStatus}
          options={['ACTIVE', 'INACTIVE', 'ANONYMISED'].map((s) => ({ value: s, label: tt(`status.${s}`) }))}
        />
        <PermissionGate anyOf={P.PIT_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {tt('casual.newPayee')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<CasualPayee>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('casual.noPayees') }}
        columns={[
          { title: tt('field.fullName'), dataIndex: 'fullName' },
          { title: tt('field.idNumber'), key: 'id', render: (_, p) => (p.nationalIdLast4 ? `${tt(`idDocType.${p.idDocType ?? 'CCCD'}`, { defaultValue: p.idDocType ?? '' })} …${p.nationalIdLast4}` : null) },
          { title: tt('field.taxCode'), dataIndex: 'taxCodeLast4', render: (x?: string | null) => (x ? `…${x}` : null) },
          { title: tt('field.residency'), dataIndex: 'residency', render: (r: string) => <ResidencyTag residency={r} /> },
          { title: tt('field.accountNo'), key: 'bank', render: (_, p) => [p.bankCode, p.accountNoLast4 ? `…${p.accountNoLast4}` : null].filter(Boolean).join(' ') },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, p) =>
              p.status !== 'ANONYMISED' ? (
                <PermissionGate anyOf={P.PIT_UPDATE}>
                  <Button size="small" onClick={() => setEditing(p)}>
                    {t('action.edit')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {editing ? <PayeeDrawer payee={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
    </>
  );
}

function PaymentsTab() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().startOf('year'), dayjs().startOf('month')]);
  const list = useCasualPayments(
    { legalEntityId: choice.legalEntityId, fromMonth: range[0].startOf('month').format(ISO_DATE), toMonth: range[1].startOf('month').format(ISO_DATE) },
    !!choice.legalEntityId,
  );
  const approve = usePitMutation(casualApi.approvePayment);
  const paid = usePitMutation(casualApi.paidPayment);
  const cancel = usePitMutation(casualApi.cancelPayment);
  const [editing, setEditing] = useState<CasualPayment | null | 'new'>(null);
  const error = approve.error ?? paid.error ?? cancel.error;

  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect
          aria-label={tt('field.legalEntity')}
          allowClear={false}
          style={{ width: 280 }}
          value={choice.legalEntityId}
          onChange={choice.setLegalEntityId}
        />
        <DatePicker.RangePicker
          picker="month"
          format="MM/YYYY"
          allowClear={false}
          aria-label={tt('field.months')}
          value={range}
          onChange={(v) => v && v[0] && v[1] && setRange([v[0], v[1]])}
        />
        <PermissionGate anyOf={P.PIT_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {tt('casual.newPayment')}
          </Button>
        </PermissionGate>
      </Space>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<CasualPayment>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        scroll={{ x: 1300 }}
        locale={{ emptyText: tt('casual.noPayments') }}
        columns={[
          { title: tt('field.paymentDate'), dataIndex: 'paymentDate', render: formatDate },
          { title: tt('field.taxMonth'), dataIndex: 'taxMonth', render: monthLabel },
          {
            title: tt('field.payee'),
            key: 'payee',
            render: (_, p) => (
              <>
                {p.payeeName}
                {p.warnings.length > 0 ? (
                  <Tooltip title={p.warnings.map((w) => tt(`warning.${w}`, { defaultValue: w })).join('; ')}>
                    <WarningOutlined style={{ color: '#faad14', marginLeft: 6 }} aria-label={tt('casual.warnings')} />
                  </Tooltip>
                ) : null}
              </>
            ),
          },
          { title: tt('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: string) => <LegalEntityName id={id} /> },
          { title: tt('field.contractRef'), dataIndex: 'contractRef' },
          { title: tt('field.gross'), dataIndex: 'grossAmount', align: 'right', render: money },
          {
            title: tt('field.withholding'),
            key: 'wh',
            render: (_, p) =>
              p.withholdingMethod
                ? `${tt(`withholding.${p.withholdingMethod}`, { defaultValue: p.withholdingMethod })}${p.withholdingRate != null ? ` (${p.withholdingRate * 100}%)` : ''}`
                : null,
          },
          { title: tt('field.pit'), dataIndex: 'pitAmount', align: 'right', render: money },
          { title: tt('field.net'), dataIndex: 'netAmount', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, p) => (
              <PermissionGate anyOf={P.PIT_UPDATE}>
                <Space wrap>
                  {p.status === 'DRAFT' ? (
                    <>
                      <Button size="small" onClick={() => setEditing(p)}>
                        {t('action.edit')}
                      </Button>
                      <ConfirmButton size="small" type="primary" title={tt('casual.approveConfirm')} onConfirm={() => approve.mutateAsync(p).then(() => fb.done(tt('casual.approved')))}>
                        {tt('action.approve')}
                      </ConfirmButton>
                    </>
                  ) : null}
                  {p.status === 'APPROVED' ? (
                    <ConfirmButton size="small" type="primary" title={tt('casual.paidConfirm')} onConfirm={() => paid.mutateAsync(p).then(() => fb.done(tt('casual.paid')))}>
                      {tt('casual.markPaid')}
                    </ConfirmButton>
                  ) : null}
                  {p.status === 'DRAFT' || p.status === 'APPROVED' ? (
                    <ConfirmButton size="small" danger title={tt('casual.cancelConfirm')} onConfirm={() => cancel.mutateAsync(p).then(() => fb.done(tt('casual.cancelled')))}>
                      {t('action.cancel')}
                    </ConfirmButton>
                  ) : null}
                </Space>
              </PermissionGate>
            ),
          },
        ]}
      />
      {editing ? <PaymentDrawer payment={editing === 'new' ? null : editing} legalEntityId={choice.legalEntityId} onClose={() => setEditing(null)} /> : null}
    </>
  );
}
