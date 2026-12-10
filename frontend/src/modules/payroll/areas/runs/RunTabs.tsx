import { useState } from 'react';
import { Alert, Button, Drawer, Empty, Modal, Select, Space, Table, Tag, Typography } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, ProblemAlert } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber, formatRate } from '@/shared/format';
import { UserName } from '../../common';
import { EMPLOYEE_STATUSES, type AttendanceView, type ChangeView, type ExceptionRow, type ResultLine, type Run, type RunEmployee, type UnlockRequest } from './api';
import { useAuditObjects, useChanges, useExceptions, useRunActions, useRunEmployee, useRunEmployees, useUnlockRequests } from './queries';
import { ComponentLabel, EmployeeStatusTag, exceptionName, ExceptionMessage, money, SeverityTag, useContributionLabels, useLineDetail } from './components';
import { RUNS_NS } from './i18n';

// ------------------------------------------------------------------------------------------------ employees

export function EmployeesTab({ run }: { run: Run }) {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const [status, setStatus] = useState<string | undefined>();
  const [open, setOpen] = useState<UUID | null>(null);
  const list = useRunEmployees(run.id, status, run.calcSeq > 0);

  if (run.calcSeq === 0) return <Empty description={tr('employees.notCalculated')} />;
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Select
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          allowClear
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={EMPLOYEE_STATUSES.map((s) => ({ value: s, label: tr(`employeeStatus.${s}`) }))}
        />
      </Space>
      <DataTable<RunEmployee>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        rowKey="employmentId"
        scroll={{ x: 1200 }}
        columns={[
          {
            title: tr('field.employeeNo'),
            dataIndex: 'employeeNo',
            fixed: 'left',
            render: (no: string, r) => (
              <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setOpen(r.employmentId)}>
                {no}
              </Button>
            ),
          },
          { title: tr('field.fullName'), dataIndex: 'fullName' },
          { title: tr('field.payBasis'), dataIndex: 'payBasis' },
          { title: tr('totals.gross'), dataIndex: 'gross', align: 'right', render: money },
          { title: tr('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
          { title: tr('totals.siEmployee'), dataIndex: 'siEmployee', align: 'right', render: money },
          { title: tr('totals.pit'), dataIndex: 'pit', align: 'right', render: money },
          { title: tr('field.deductions'), dataIndex: 'deductions', align: 'right', render: money },
          { title: tr('totals.net'), dataIndex: 'net', align: 'right', render: (v?: number | null) => <b>{money(v)}</b> },
          { title: tr('totals.employerCost'), dataIndex: 'employerCost', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <EmployeeStatusTag status={s} /> },
        ]}
      />
      {open ? <EmployeeResultDrawer run={run} employmentId={open} onClose={() => setOpen(null)} /> : null}
    </>
  );
}

function EmployeeResultDrawer({ run, employmentId, onClose }: { run: Run; employmentId: UUID; onClose: () => void }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const contribution = useContributionLabels();
  const lineDetail = useLineDetail();
  const q = useRunEmployee(run.id, employmentId);
  const d = q.data;
  const e = d?.employee;
  return (
    <Drawer open onClose={onClose} width={1000} title={e ? `${e.employeeNo} – ${e.fullName}` : tr('employees.result')}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {e ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: tr('totals.gross'), value: money(e.gross) },
              { label: tr('field.taxable'), value: money(e.taxable) },
              { label: tr('totals.siEmployee'), value: money(e.siEmployee) },
              { label: tr('totals.pit'), value: money(e.pit) },
              { label: tr('field.deductions'), value: money(e.deductions) },
              { label: tr('totals.net'), value: <b>{money(e.net)}</b> },
              { label: tr('totals.siEmployer'), value: money(e.siEmployer) },
              { label: tr('totals.employerCost'), value: money(e.employerCost) },
              { label: tr('field.payBasis'), value: e.payBasis },
            ]}
          />
          <Typography.Title level={5}>{tr('employees.lines')}</Typography.Title>
          <Table<ResultLine>
            size="small"
            rowKey={(l) => `${l.lineSeq}-${l.componentCode}-${l.segmentKey ?? ''}`}
            pagination={false}
            dataSource={d.lines}
            columns={[
              { title: tr('field.component'), key: 'c', render: (_, l) => <ComponentLabel code={l.componentCode} name={l.componentName} information={l.kind === 'INFORMATION'} /> },
              {
                title: tr('field.segment'),
                key: 's',
                render: (_, l) => (l.segmentFrom ? `${formatDate(l.segmentFrom)} – ${l.segmentTo ? formatDate(l.segmentTo) : ''}` : null),
              },
              { title: tr('field.quantity'), dataIndex: 'quantity', align: 'right', render: (v?: number | null) => formatNumber(v) },
              { title: tr('field.rate'), dataIndex: 'rate', align: 'right', render: (_, l) => formatRate(l) },
              {
                title: tr('field.amount'),
                dataIndex: 'amount',
                align: 'right',
                render: (v: number | null | undefined, l) =>
                  l.kind === 'INFORMATION' ? <Typography.Text type="secondary" italic>{money(v)}</Typography.Text> : <b>{money(v)}</b>,
              },
              { title: tr('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
              { title: tr('field.exempt'), dataIndex: 'exempt', align: 'right', render: money },
              {
                title: tr('field.detail'),
                key: 'd',
                render: (_, l) => (
                  <Space size={4} wrap>
                    {l.retroOfPeriod ? <Tag color="purple">{tr('employees.retro', { month: `${l.retroOfPeriod.slice(5, 7)}/${l.retroOfPeriod.slice(0, 4)}` })}</Tag> : null}
                    {l.detail ? <Typography.Text type="secondary">{lineDetail(l.detail)}</Typography.Text> : null}
                  </Space>
                ),
              },
            ]}
          />
          {d.contributions.length > 0 ? (
            <>
              <Typography.Title level={5} style={{ marginTop: 16 }}>
                {tr('employees.contributions')}
              </Typography.Title>
              <Table
                size="small"
                rowKey={(c) => String(c.type)}
                pagination={false}
                dataSource={d.contributions}
                columns={[
                  { title: tr('field.contributionType'), dataIndex: 'type', render: (c: string) => contribution.type(c) },
                  { title: tr('field.basis'), dataIndex: 'basis', align: 'right', render: money },
                  { title: tr('field.employee'), dataIndex: 'employee', align: 'right', render: money },
                  { title: tr('field.employer'), dataIndex: 'employer', align: 'right', render: money },
                  { title: tr('field.contributionStatus'), dataIndex: 'status', render: (c: string) => contribution.status(c) },
                ]}
              />
            </>
          ) : null}
        </>
      ) : null}
    </Drawer>
  );
}

// ------------------------------------------------------------------------------------------------ exceptions

export function ExceptionsTab({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const q = useExceptions(run.id, run.calcSeq > 0);
  const r = q.data;
  if (run.calcSeq === 0) return <Empty description={tr('employees.notCalculated')} />;
  return (
    <>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {r ? (
        <Space direction="vertical" style={{ width: '100%' }}>
          {r.blocking ? <Alert type="error" showIcon message={tr('exceptions.blocking')} /> : <Alert type="success" showIcon message={tr('exceptions.notBlocking')} />}
          {Object.keys(r.byCode).length > 0 ? (
            <Space wrap>
              {Object.entries(r.byCode).map(([code, n]) => (
                <Tag key={code} title={code}>
                  {exceptionName(tr, code)}: {n}
                </Tag>
              ))}
            </Space>
          ) : null}
          {r.run.length > 0 ? (
            <Table
              size="small"
              rowKey="code"
              pagination={false}
              dataSource={r.run}
              columns={[
                { title: tr('field.severity'), dataIndex: 'severity', width: 120, render: (s: string) => <SeverityTag severity={s} /> },
                { title: tr('field.exception'), dataIndex: 'code', render: (c: string) => <span title={c}>{exceptionName(tr, c)}</span> },
                { title: tr('field.message'), dataIndex: 'message', render: (m: string | null, e: { code: string }) => <ExceptionMessage code={e.code} message={m} /> },
              ]}
            />
          ) : null}
          <DataTable<ExceptionRow>
            data={r.employees}
            rowKey={(e) => `${e.employmentId}-${e.code}`}
            locale={{ emptyText: tr('exceptions.none') }}
            columns={[
              { title: tr('field.severity'), dataIndex: 'severity', width: 120, render: (s: string) => <SeverityTag severity={s} /> },
              { title: tr('field.employeeNo'), dataIndex: 'employeeNo' },
              { title: tr('field.fullName'), dataIndex: 'fullName' },
              { title: tr('field.exception'), dataIndex: 'code', render: (c: string) => <span title={c}>{exceptionName(tr, c)}</span> },
              { title: tr('field.message'), dataIndex: 'message', render: (m: string | null, e: { code: string }) => <ExceptionMessage code={e.code} message={m} /> },
            ]}
          />
        </Space>
      ) : null}
    </>
  );
}

// ------------------------------------------------------------------------------------------------ changes

export function ChangesTab({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const q = useChanges(run.id);
  return (
    <>
      <Typography.Paragraph type="secondary">{tr('changes.hint')}</Typography.Paragraph>
      <DataTable<ChangeView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowKey={(c) => `${c.employmentId}-${c.kind}-${c.componentCode ?? ''}`}
        locale={{ emptyText: tr('changes.none') }}
        columns={[
          { title: tr('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: tr('field.fullName'), dataIndex: 'fullName' },
          { title: tr('field.kind'), dataIndex: 'kind', render: (k: string) => tr(`changes.kind.${k}`, { defaultValue: k }) },
          { title: tr('field.component'), dataIndex: 'componentCode', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
          { title: tr('changes.previous'), dataIndex: 'previous', align: 'right', render: money },
          { title: tr('changes.current'), dataIndex: 'current', align: 'right', render: money },
          {
            title: tr('changes.delta'),
            dataIndex: 'delta',
            align: 'right',
            render: (v?: number | null) => (v == null ? null : <Typography.Text type={v < 0 ? 'danger' : 'success'}>{(v > 0 ? '+' : '') + money(v)}</Typography.Text>),
          },
        ]}
      />
    </>
  );
}

// ------------------------------------------------------------------------------------------------ attendance

export function AttendanceTab({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  return (
    <>
      <Typography.Paragraph type="secondary">{tr('attendance.hint')}</Typography.Paragraph>
      <Table<AttendanceView>
        size="small"
        rowKey={(a) => `${a.attResultId}-${a.resultVersion}-${a.employmentId ?? ''}`}
        pagination={false}
        dataSource={run.attendance}
        locale={{ emptyText: tr('attendance.none') }}
        columns={[
          { title: tr('attendance.scope'), dataIndex: 'scope', render: (s: string) => tr(`attendance.scopeName.${s}`, { defaultValue: s }) },
          { title: tr('attendance.kind'), dataIndex: 'kind', render: (k: string) => tr(`attendance.kindName.${k}`, { defaultValue: k }) },
          { title: tr('attendance.version'), dataIndex: 'resultVersion', align: 'right' },
          { title: tr('attendance.hold'), dataIndex: 'holdStatus', render: (s: string) => <Tag>{tr(`attendance.holdStatus.${s}`, { defaultValue: s })}</Tag> },
          { title: tr('attendance.acquired'), dataIndex: 'holdAcquiredAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
          { title: tr('attendance.released'), dataIndex: 'holdReleasedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
          { title: tr('attendance.releaseReason'), dataIndex: 'releaseReason', render: (r?: string | null) => (r ? tr(`attendance.releaseReasonName.${r}`, { defaultValue: r }) : null) },
        ]}
      />
    </>
  );
}

// ------------------------------------------------------------------------------------------------ unlock requests

export function UnlocksTab({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const q = useUnlockRequests(run.id);
  return (
    <DataTable<UnlockRequest>
      data={q.data}
      isLoading={q.isLoading}
      error={q.error}
      locale={{ emptyText: tr('unlocks.none') }}
      columns={[
        { title: tr('unlocks.requestedAt'), dataIndex: 'requestedAt', render: (d: string) => formatDateTime(d) },
        { title: tr('unlocks.requestedBy'), dataIndex: 'requestedBy', render: (id?: UUID | null) => <UserName id={id} /> },
        { title: tr('field.reason'), dataIndex: 'reason' },
        { title: tr('unlocks.status'), dataIndex: 'status', render: (s: string) => <Tag>{tr(`unlocks.statusName.${s}`, { defaultValue: s })}</Tag> },
        { title: tr('unlocks.decidedAt'), dataIndex: 'decidedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
        { title: tr('unlocks.failure'), dataIndex: 'failure' },
      ]}
    />
  );
}

// ------------------------------------------------------------------------------------------------ audit

export function AuditTab({ run }: { run: Run }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const { t } = useTranslation();
  const q = useAuditObjects(run.id);
  return (
    <>
      <Typography.Paragraph type="secondary">{tr('audit.hint')}</Typography.Paragraph>
      <DataTable
        data={q.data?.objects}
        isLoading={q.isLoading}
        error={q.error}
        rowKey={(o) => `${o.objectType}-${o.objectId}`}
        locale={{ emptyText: tr('audit.none') }}
        columns={[
          { title: tr('audit.module'), dataIndex: 'module' },
          { title: tr('audit.objectType'), dataIndex: 'objectType', render: (v: string) => <code>{v}</code> },
          { title: tr('audit.label'), dataIndex: 'label' },
          { title: tr('audit.status'), dataIndex: 'status', render: (s?: string | null) => (s ? t(`status.${s}`, { defaultValue: s }) : null) },
          { title: tr('audit.createdAt'), dataIndex: 'createdAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
        ]}
      />
    </>
  );
}

// ------------------------------------------------------------------------------------------------ reproduce

/** Replays the stored inputs and compares result hashes (NFR-PAY reproducibility). */
export function ReproduceButton({ runId }: { runId: UUID }) {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const { reproduce } = useRunActions(runId);
  const [open, setOpen] = useState(false);
  const r = reproduce.data;
  return (
    <>
      <Button
        icon={<SafetyCertificateOutlined />}
        loading={reproduce.isPending}
        onClick={() => {
          setOpen(true);
          reproduce.mutate();
        }}
      >
        {tr('reproduce.button')}
      </Button>
      <Modal open={open} title={tr('reproduce.title')} onCancel={() => setOpen(false)} footer={<Button onClick={() => setOpen(false)}>{t('action.close')}</Button>}>
        {reproduce.error ? <ProblemAlert error={reproduce.error} /> : null}
        {r ? (
          <>
            <Alert
              type={r.matched === r.checked ? 'success' : 'error'}
              showIcon
              message={tr('reproduce.result', { matched: r.matched, checked: r.checked })}
              style={{ marginBottom: 12 }}
            />
            {r.mismatches.length > 0 ? (
              <Table
                size="small"
                rowKey="employmentId"
                pagination={false}
                dataSource={r.mismatches}
                columns={[
                  { title: tr('field.employeeNo'), dataIndex: 'employeeNo' },
                  { title: tr('reproduce.error'), key: 'e', render: (_, m) => m.error ?? tr('reproduce.hashDiffers') },
                ]}
              />
            ) : null}
          </>
        ) : null}
      </Modal>
    </>
  );
}
