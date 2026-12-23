import { useState } from 'react';
import { Alert, Button, Progress, Space, Tabs } from 'antd';
import { CalculatorOutlined, SendOutlined, TeamOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PAY_NS, usePayGroupsLookup } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { CALCULABLE, POPULATION_TYPES, type Run } from './api';
import { useDeleteRun, useRun, useRunActions } from './queries';
import { PaidModal, PopulationDrawer, ReasonModal } from './forms';
import { RunStatusTag, RunTypeLabel, TotalsCards } from './components';
import { AttendanceTab, AuditTab, ChangesTab, EmployeesTab, ExceptionsTab, ReproduceButton, UnlocksTab } from './RunTabs';
import { RunExports } from './RunExports';
import { RUNS_NS } from './i18n';
import { RunControlTab } from '../run-control/RunControlTab'; // Dev2 pay-p2
import { RUN_CONTROL_NS } from '../run-control/i18n';

type Dialog = 'cancel' | 'unlock' | 'release' | 'paid' | 'population' | null;

const isCalculating = (r: Run) => r.calcPhase === 'SNAPSHOTTING' || r.calcPhase === 'CALCULATING';

/** One payroll run: lifecycle actions by status and permission, totals, results, exceptions, approvals, audit. */
export function RunDetailPage({ runId }: { runId: UUID }) {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const { t: tc } = useTranslation(RUN_CONTROL_NS);
  const fb = useFeedback();
  const navigate = useNavigate();
  const query = useRun(runId);
  const groups = usePayGroupsLookup();
  const actions = useRunActions(runId);
  const remove = useDeleteRun();
  const [dialog, setDialog] = useState<Dialog>(null);
  const canUpdate = usePermission(P.RUN_UPDATE);
  const canSubmit = usePermission(P.RUN_SUBMIT);
  const canUnlock = usePermission(P.RUN_UNLOCK);
  const canPay = usePermission(P.RUN_PAY);
  const run = query.data;

  const act = (fn: () => Promise<unknown>, done: string) => async () => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  if (!run) {
    return (
      <div>
        <PageHeader title={tr('title')} breadcrumb={[{ label: tr('title'), to: '/payroll/runs' }, { label: '…' }]} />
        {query.error ? <ProblemAlert error={query.error} /> : null}
      </div>
    );
  }

  const busy = isCalculating(run);
  const neverApproved = !run.approvedAt;
  const calculable = CALCULABLE.includes(run.status) && !busy;
  const hasResults = run.calcSeq > 0;
  const group = groups.data?.find((g) => g.id === run.payGroupId);

  const buttons = [
    canUpdate && calculable ? (
      <ConfirmButton key="calc" type="primary" icon={<CalculatorOutlined />} title={tr('action.calculateConfirm')} onConfirm={act(() => actions.calculate.mutateAsync(), tr('action.calculateDone'))}>
        {hasResults ? tr('action.recalculate') : tr('action.calculate')}
      </ConfirmButton>
    ) : null,
    canUpdate && calculable && POPULATION_TYPES.includes(run.runType) ? (
      <Button key="pop" icon={<TeamOutlined />} onClick={() => setDialog('population')}>
        {tr('population.button')}
      </Button>
    ) : null,
    canUpdate && run.inputsChanged && ['DRAFT', 'CALCULATED'].includes(run.status) ? (
      <ConfirmButton key="defer" title={tr('action.deferConfirm')} onConfirm={act(() => actions.defer.mutateAsync(), tr('action.deferDone'))}>
        {tr('action.defer')}
      </ConfirmButton>
    ) : null,
    canSubmit && run.status === 'CALCULATED' ? (
      <ConfirmButton key="submit" type="primary" icon={<SendOutlined />} title={tr('action.submitConfirm')} onConfirm={act(() => actions.submit.mutateAsync(), tr('action.submitDone'))}>
        {tr('action.submit')}
      </ConfirmButton>
    ) : null,
    canSubmit && run.status === 'SUBMITTED' ? (
      <ConfirmButton key="withdraw" title={tr('action.withdrawConfirm')} onConfirm={act(() => actions.withdraw.mutateAsync(), tr('action.withdrawDone'))}>
        {tr('action.withdraw')}
      </ConfirmButton>
    ) : null,
    canSubmit && run.status === 'SUBMITTED' ? (
      <Button key="release" onClick={() => setDialog('release')}>
        {tr('action.releaseHold')}
      </Button>
    ) : null,
    canPay && run.status === 'APPROVED' ? (
      <Button key="paid" type="primary" onClick={() => setDialog('paid')}>
        {tr('action.paid')}
      </Button>
    ) : null,
    canUnlock && run.status === 'APPROVED' ? (
      <Button key="unlock" onClick={() => setDialog('unlock')}>
        {tr('action.unlock')}
      </Button>
    ) : null,
    canPay && run.status === 'PAID' ? (
      <ConfirmButton key="close" type="primary" title={tr('action.closeConfirm')} onConfirm={act(() => actions.close.mutateAsync(), tr('action.closeDone'))}>
        {tr('action.close')}
      </ConfirmButton>
    ) : null,
    hasResults ? <ReproduceButton key="repro" runId={run.id} /> : null,
    // US-PAY-035: only for a caller who sees the amounts (masked totals are null)
    hasResults && !busy && run.totals?.gross != null ? <RunExports key="export" run={run} /> : null,
    canUpdate && neverApproved && ['DRAFT', 'CALCULATED', 'REJECTED'].includes(run.status) && !busy ? (
      <Button key="cancel" danger onClick={() => setDialog('cancel')}>
        {tr('action.cancel')}
      </Button>
    ) : null,
    canUpdate && neverApproved && run.status === 'DRAFT' && !busy ? (
      <ConfirmButton
        key="delete"
        danger
        title={tr('action.deleteConfirm')}
        onConfirm={async () => {
          try {
            await remove.mutateAsync(run.id);
            fb.done(tr('action.deleteDone'));
            void navigate({ to: '/payroll/runs' });
          } catch (e) {
            fb.failed(e);
          }
        }}
      >
        {t('action.delete')}
      </ConfirmButton>
    ) : null,
  ].filter(Boolean);

  return (
    <div>
      <PageHeader
        title={
          <Space>
            {tr('detailTitle', { no: run.runNo })}
            <RunStatusTag status={run.status} />
          </Space>
        }
        breadcrumb={[{ label: tr('title'), to: '/payroll/runs' }, { label: run.runNo }]}
        extra={<Space wrap>{buttons}</Space>}
      />
      <RunAlerts run={run} />
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: tp('period.payGroup'), value: group ? `${group.code} – ${group.nameVi}` : null },
          { label: tr('field.month'), value: `${run.periodMonth.slice(5, 7)}/${run.periodMonth.slice(0, 4)}` },
          { label: tr('field.runType'), value: <RunTypeLabel runType={run.runType} subtypeCode={run.subtypeCode} /> },
          { label: tr('field.paymentDate'), value: run.paymentDate ? formatDate(run.paymentDate) : null, hideEmpty: true },
          { label: tr('field.taxMonth'), value: run.taxMonth ? `${run.taxMonth.slice(5, 7)}/${run.taxMonth.slice(0, 4)}` : null, hideEmpty: true },
          { label: tr('field.pitMonthMode'), value: run.pitMonthMode ? tr(`pitMonthMode.${run.pitMonthMode}`) : null, hideEmpty: true },
          { label: tr('field.calcSeq'), value: hasResults ? `#${run.calcSeq} · ${run.calcFinishedAt ? formatDateTime(run.calcFinishedAt) : ''}` : null, hideEmpty: true },
          { label: tr('field.calcMode'), value: run.calcMode ? tr(`calcMode.${run.calcMode}`) : null, hideEmpty: true },
          { label: tr('field.legalPack'), value: run.legalPackVersion != null ? `v${run.legalPackVersion}` : null, hideEmpty: true },
          { label: tr('field.codeVersion'), value: run.codeVersion, hideEmpty: true },
          { label: tr('field.submittedAt'), value: run.submittedAt ? formatDateTime(run.submittedAt) : null, hideEmpty: true },
          { label: tr('field.approvedAt'), value: run.approvedAt ? formatDateTime(run.approvedAt) : null, hideEmpty: true },
          { label: tr('field.paidAt'), value: run.paidAt ? formatDateTime(run.paidAt) : null, hideEmpty: true },
          { label: tr('field.enabledComponents'), value: run.enabledComponents?.length ? run.enabledComponents.join(', ') : null, hideEmpty: true },
        ]}
      />
      <TotalsCards totals={run.totals} />
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: 'employees', label: tr('tab.employees'), children: <EmployeesTab run={run} /> },
          { key: 'exceptions', label: tr('tab.exceptions'), children: <ExceptionsTab run={run} /> },
          { key: 'changes', label: tr('tab.changes'), children: <ChangesTab run={run} /> },
          { key: 'attendance', label: tr('tab.attendance'), children: <AttendanceTab run={run} /> },
          { key: 'unlocks', label: tr('tab.unlocks'), children: <UnlocksTab run={run} /> },
          { key: 'audit', label: tr('tab.audit'), children: <AuditTab run={run} /> },
          { key: 'control', label: tc('tab'), children: <RunControlTab run={run} /> }, // Dev2 pay-p2
        ]}
      />
      {dialog === 'cancel' ? (
        <ReasonModal title={tr('action.cancel')} description={tr('action.cancelHint')} danger onSubmit={(r) => actions.cancel.mutateAsync(r)} onClose={() => setDialog(null)} />
      ) : null}
      {dialog === 'unlock' ? (
        <ReasonModal title={tr('action.unlock')} description={tr('action.unlockHint')} onSubmit={(r) => actions.unlock.mutateAsync(r)} onClose={() => setDialog(null)} />
      ) : null}
      {dialog === 'release' ? (
        <ReasonModal title={tr('action.releaseHold')} description={tr('action.releaseHoldHint')} optional onSubmit={(r) => actions.releaseHold.mutateAsync(r || undefined)} onClose={() => setDialog(null)} />
      ) : null}
      {dialog === 'paid' ? <PaidModal run={run} onClose={() => setDialog(null)} /> : null}
      {dialog === 'population' ? <PopulationDrawer run={run} onClose={() => setDialog(null)} /> : null}
    </div>
  );
}

function RunAlerts({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const alerts = [];
  if (isCalculating(run)) {
    const pct = run.chunkCount ? Math.round((run.chunksDone * 100) / run.chunkCount) : 0;
    alerts.push(
      <Alert
        key="calc"
        type="info"
        showIcon
        message={tr(`alert.${run.calcPhase}`)}
        description={run.chunkCount ? <Progress percent={pct} size="small" format={() => `${run.chunksDone}/${run.chunkCount}`} /> : undefined}
      />,
    );
  }
  if (run.calcPhase === 'FAILED' || run.calcError) alerts.push(<Alert key="err" type="error" showIcon message={tr('alert.failed')} description={run.calcError} />);
  if (run.stale) alerts.push(<Alert key="stale" type="warning" showIcon message={tr('alert.stale')} description={run.staleReason} />);
  if (run.inputsChanged) alerts.push(<Alert key="inputs" type="warning" showIcon message={tr('alert.inputsChanged')} />);
  if (run.calcMode === 'PROVISIONAL' && !['CANCELLED', 'CLOSED'].includes(run.status)) alerts.push(<Alert key="prov" type="warning" showIcon message={tr('alert.provisional')} />);
  if (run.status === 'REJECTED') alerts.push(<Alert key="rej" type="error" showIcon message={tr('alert.rejected')} />);
  if (run.status === 'CANCELLED') alerts.push(<Alert key="can" type="info" showIcon message={tr('alert.cancelled')} description={run.cancelReason} />);
  if (alerts.length === 0) return null;
  return (
    <Space direction="vertical" style={{ width: '100%', marginBottom: 16 }}>
      {alerts}
    </Space>
  );
}
