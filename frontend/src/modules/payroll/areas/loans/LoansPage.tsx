import { useState } from 'react';
import { Alert, Button, Card, Drawer, Select, Space, Statistic, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import { EmployeeSelect, LegalEntitySelect, runMonth, useLegalEntities } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { LOAN_STATUSES, type Loan } from './api';
import { useLoan, useLoanActions, useLoanBalance, useLoans } from './queries';
import { CreateLoanDrawer, LoanActionModal, type LoanDialog } from './forms';
import { LoanSchedule, LoanStatusTag } from './components';
import { InterestPanel } from './interest';
import { LOANS_NS } from './i18n';

/** Employee loans and advances (US-PAY-089): by legal entity or employee, create, approve, pause, repay, write off. */
export function LoansPage() {
  const { t } = useTranslation(LOANS_NS);
  const les = useLegalEntities();
  const [picked, setPicked] = useState<UUID | null | undefined>();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [creating, setCreating] = useState(false);
  const [open, setOpen] = useState<UUID | null>(null);
  // the first legal entity until the user picks (or clears) one
  const legalEntityId = picked === undefined ? les.data?.[0]?.id : (picked ?? undefined);
  const list = useLoans({ legalEntityId, employmentId, status });
  const rows = [...(list.data ?? [])].sort((a, b) => b.startMonth.localeCompare(a.startMonth) || a.loanNo.localeCompare(b.loanNo));

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.LOAN_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('create.button')}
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
            style={{ width: 180 }}
            value={status}
            onChange={setStatus}
            options={LOAN_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      {employmentId ? <BalanceCard employmentId={employmentId} /> : null}
      {!legalEntityId && !employmentId ? <Alert type="info" showIcon message={t('pickFilter')} /> : null}
      {legalEntityId || employmentId ? (
        <DataTable<Loan>
          data={rows}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('empty') }}
          onRow={(l) => ({ onClick: () => setOpen(l.id), style: { cursor: 'pointer' } })}
          columns={[
            { title: t('field.loanNo'), dataIndex: 'loanNo', render: (n: string) => <code>{n}</code> },
            { title: t('field.employee'), key: 'emp', render: (_, l) => `${l.employeeNo ?? ''} – ${l.fullName ?? ''}` },
            { title: t('field.loanType'), dataIndex: 'loanType', render: (x: string) => t(`loanType.${x}`, { defaultValue: x }) },
            { title: t('field.principal'), dataIndex: 'principal', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.outstanding'), dataIndex: 'outstanding', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.instalment'), key: 'inst', align: 'right', render: (_, l) => (l.installmentAmount != null ? `${formatMoney(l.installmentAmount)} × ${l.installmentCount ?? ''}` : '') },
            { title: t('field.startMonth'), dataIndex: 'startMonth', render: (d: string) => runMonth(d) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <LoanStatusTag status={s} /> },
          ]}
        />
      ) : null}
      {creating ? (
        <CreateLoanDrawer
          legalEntityId={legalEntityId}
          onClose={() => setCreating(false)}
          onCreated={(id) => {
            setCreating(false);
            setOpen(id);
          }}
        />
      ) : null}
      {open ? <LoanDrawer id={open} onClose={() => setOpen(null)} /> : null}
    </div>
  );
}

function BalanceCard({ employmentId }: { employmentId: UUID }) {
  const { t } = useTranslation(LOANS_NS);
  const q = useLoanBalance(employmentId);
  if (q.error) return <ProblemAlert error={q.error} style={{ marginBottom: 12 }} />;
  if (!q.data) return null;
  const next = q.data.loans.filter((l) => l.nextDueMonth).sort((a, b) => (a.nextDueMonth ?? '').localeCompare(b.nextDueMonth ?? ''))[0];
  return (
    <Card size="small" style={{ marginBottom: 12 }}>
      <Space size="large" wrap>
        <Statistic title={t('balance.total')} value={q.data.totalOutstanding} formatter={(v) => formatMoney(Number(v))} />
        <Statistic title={t('balance.loans')} value={q.data.loans.length} />
        {next ? (
          <Typography.Text type="secondary">
            {t('balance.next', { month: runMonth(next.nextDueMonth as string), amount: formatMoney(next.nextInstalment ?? 0), no: next.loanNo })}
          </Typography.Text>
        ) : null}
      </Space>
    </Card>
  );
}

function LoanDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const q = useLoan(id);
  const actions = useLoanActions(id);
  const canUpdate = usePermission(P.LOAN_UPDATE);
  const [dialog, setDialog] = useState<LoanDialog | null>(null);
  const l = q.data;

  const act = (fn: () => Promise<unknown>, done: string) => async () => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  const open = l && (l.status === 'ACTIVE' || l.status === 'PAUSED');
  const buttons = l && canUpdate
    ? [
        l.status === 'DRAFT' ? (
          <ConfirmButton key="submit" type="primary" title={t('action.submitConfirm')} onConfirm={act(() => actions.submit.mutateAsync(l.version), t('action.submitDone'))}>
            {t('action.submit')}
          </ConfirmButton>
        ) : null,
        l.status === 'DRAFT' ? (
          <ConfirmButton key="cancel" danger title={t('action.cancelConfirm')} onConfirm={act(() => actions.cancel.mutateAsync(l.version), t('action.cancelDone'))}>
            {t('action.cancel')}
          </ConfirmButton>
        ) : null,
        l.status === 'ACTIVE' ? (
          <Button key="pause" onClick={() => setDialog('pause')}>
            {t('action.pause')}
          </Button>
        ) : null,
        l.status === 'PAUSED' ? (
          <Button key="resume" onClick={() => setDialog('resume')}>
            {t('action.resume')}
          </Button>
        ) : null,
        open ? (
          <Button key="repay" onClick={() => setDialog('repay')}>
            {t('action.repay')}
          </Button>
        ) : null,
        open ? (
          <Button key="writeOff" danger onClick={() => setDialog('writeOff')}>
            {t('action.writeOff')}
          </Button>
        ) : null,
      ].filter(Boolean)
    : [];

  return (
    <Drawer
      open
      width={900}
      onClose={onClose}
      title={
        l ? (
          <Space>
            {t('detail.title', { no: l.loanNo })}
            <LoanStatusTag status={l.status} />
          </Space>
        ) : (
          t('title')
        )
      }
      extra={<Space wrap>{buttons}</Space>}
    >
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {l ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.employee'), value: `${l.employeeNo ?? ''} – ${l.fullName ?? ''}` },
              { label: t('field.loanType'), value: t(`loanType.${l.loanType}`, { defaultValue: l.loanType }) },
              { label: t('field.principal'), value: formatMoney(l.principal) },
              { label: t('field.outstanding'), value: formatMoney(l.outstanding) },
              { label: t('field.startMonth'), value: runMonth(l.startMonth) },
              { label: t('field.component'), value: l.componentCode, hideEmpty: true },
              { label: t('field.disbursedAt'), value: l.disbursedAt ? formatDate(l.disbursedAt) : null, hideEmpty: true },
              { label: t('field.settledAt'), value: l.settledAt ? formatDate(l.settledAt) : null, hideEmpty: true },
              { label: t('field.pauseFrom'), value: l.pausedFrom ? `${runMonth(l.pausedFrom)} · ${l.pauseReason ?? ''}` : null, hideEmpty: true },
              { label: t('field.note'), value: l.note, hideEmpty: true },
            ]}
          />
          {l.status === 'PENDING_APPROVAL' ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('detail.pending')} /> : null}
          <LoanSchedule schedule={l.schedule ?? []} transactions={l.transactions ?? []} />
          <InterestPanel loan={l} />
        </>
      ) : null}
      {dialog && l ? (
        <LoanActionModal
          kind={dialog}
          onClose={() => setDialog(null)}
          onSubmit={(v) => {
            switch (dialog) {
              case 'pause':
                return actions.pause.mutateAsync({ fromMonth: v.fromMonth as string, reason: v.reason as string, version: l.version });
              case 'resume':
                return actions.resume.mutateAsync({ fromMonth: v.fromMonth as string, version: l.version });
              case 'repay':
                return actions.repay.mutateAsync({ amount: v.amount as number, date: v.date as string, note: v.note, version: l.version });
              default:
                return actions.writeOff.mutateAsync({ reason: v.reason as string, version: l.version });
            }
          }}
        />
      ) : null}
    </Drawer>
  );
}
