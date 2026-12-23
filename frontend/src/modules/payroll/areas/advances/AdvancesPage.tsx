import { useState } from 'react';
import { Alert, Button, Empty, Select, Space, Table } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import { EmployeeSelect, LegalEntitySelect, runMonth, useLegalEntities } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { EmploymentBar, useEssEmployment } from '../ess/shared';
import { ADVANCE_STATUSES, type Advance } from './api';
import { useAdvancePaid, useAdvances, useCancelAdvance, useCancelMyAdvance, useMyAdvances } from './queries';
import { AdvanceStatusTag, RequestAdvanceDrawer } from './forms';
import { ADVANCES_NS } from './i18n';

/** Salary advances for C&amp;B (BR-PAY-090): by legal entity or employee, request, mark paid, cancel. */
export function AdvancesPage() {
  const { t } = useTranslation(ADVANCES_NS);
  const fb = useFeedback();
  const les = useLegalEntities();
  const [picked, setPicked] = useState<UUID | null | undefined>();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [requesting, setRequesting] = useState(false);
  const canUpdate = usePermission(P.ADVANCE_UPDATE);
  const legalEntityId = picked === undefined ? les.data?.[0]?.id : (picked ?? undefined);
  const list = useAdvances({ legalEntityId, employmentId, status });
  const paid = useAdvancePaid();
  const cancel = useCancelAdvance();

  const act = (fn: () => Promise<unknown>, done: string) => async () => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.ADVANCE_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setRequesting(true)}>
              {t('request.button')}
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
            style={{ width: 200 }}
            value={status}
            onChange={setStatus}
            options={ADVANCE_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      {!legalEntityId && !employmentId ? <Alert type="info" showIcon message={t('pickFilter')} /> : null}
      {legalEntityId || employmentId ? (
        <DataTable<Advance>
          data={list.data ?? []}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('empty') }}
          columns={[
            { title: t('field.requestNo'), dataIndex: 'requestNo', render: (n: string) => <code>{n}</code> },
            { title: t('field.employee'), key: 'emp', render: (_, a) => `${a.employeeNo ?? ''} – ${a.fullName ?? ''}` },
            { title: t('field.deductionMonth'), dataIndex: 'deductionMonth', render: (d: string) => runMonth(d) },
            { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.capAmount'), dataIndex: 'capAmount', align: 'right', render: (v?: number | null) => (v == null ? '' : formatMoney(v)) },
            { title: t('field.payChannel'), dataIndex: 'payChannel', render: (c: string) => t(`channel.${c}`, { defaultValue: c }) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <AdvanceStatusTag status={s} /> },
            { title: t('field.paidAt'), dataIndex: 'paidAt', render: (d?: string | null) => (d ? formatDate(d) : '') },
            {
              title: '',
              key: 'actions',
              align: 'right',
              render: (_, a) =>
                canUpdate ? (
                  <Space>
                    {a.status === 'APPROVED' ? (
                      <ConfirmButton size="small" title={t('action.paidConfirm')} onConfirm={act(() => paid.mutateAsync({ id: a.id, paidAt: null, version: a.version }), t('action.paidDone'))}>
                        {t('action.paid')}
                      </ConfirmButton>
                    ) : null}
                    {a.status === 'PENDING_APPROVAL' || a.status === 'APPROVED' ? (
                      <ConfirmButton size="small" danger title={t('action.cancelConfirm')} onConfirm={act(() => cancel.mutateAsync({ id: a.id, reason: null, version: a.version }), t('action.cancelDone'))}>
                        {t('action.cancel')}
                      </ConfirmButton>
                    ) : null}
                  </Space>
                ) : null,
            },
          ]}
        />
      ) : null}
      {requesting ? <RequestAdvanceDrawer self={false} legalEntityId={legalEntityId} onClose={() => setRequesting(false)} /> : null}
    </div>
  );
}

/** "My salary advances" (ESS, BR-PAY-090): ask for an advance within the cap, follow and withdraw it. */
export function MyAdvancesPage() {
  const { t } = useTranslation(ADVANCES_NS);
  const fb = useFeedback();
  const choice = useEssEmployment();
  const q = useMyAdvances(choice.employmentId);
  const cancel = useCancelMyAdvance();
  const [requesting, setRequesting] = useState(false);
  const rows = q.data ?? [];
  return (
    <div>
      <PageHeader
        title={t('mine.title')}
        subTitle={t('mine.subTitle')}
        extra={
          <Space>
            <EmploymentBar choice={choice} />
            {choice.employmentId ? (
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setRequesting(true)}>
                {t('request.button')}
              </Button>
            ) : null}
          </Space>
        }
      />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.data && rows.length === 0 ? <Empty description={t('mine.empty')} /> : null}
      {rows.length > 0 ? (
        <Table<Advance>
          rowKey="id"
          size="small"
          pagination={false}
          dataSource={rows}
          columns={[
            { title: t('field.requestNo'), dataIndex: 'requestNo', render: (n: string) => <code>{n}</code> },
            { title: t('field.deductionMonth'), dataIndex: 'deductionMonth', render: (d: string) => runMonth(d) },
            { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <AdvanceStatusTag status={s} /> },
            {
              title: '',
              key: 'cancel',
              align: 'right',
              render: (_, a) =>
                a.status === 'PENDING_APPROVAL' ? (
                  <ConfirmButton
                    size="small"
                    danger
                    title={t('action.withdrawConfirm')}
                    onConfirm={async () => {
                      try {
                        await cancel.mutateAsync({ id: a.id, version: a.version });
                        fb.done(t('action.cancelDone'));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('action.withdraw')}
                  </ConfirmButton>
                ) : null,
            },
          ]}
        />
      ) : null}
      {requesting && choice.employmentId ? <RequestAdvanceDrawer self employmentId={choice.employmentId} onClose={() => setRequesting(false)} /> : null}
    </div>
  );
}
