import { useState } from 'react';
import { Alert, Button, Input, Select, Space, Tabs } from 'antd';
import { FilePdfOutlined, PrinterOutlined, SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney } from '@/shared/format';
import { ApprovedRunSelect, Flag, openLink, useApprovedRunChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { PAYSLIP_STATUSES, type Payslip, type PrintBatch } from './api';
import { useBatchPdf, useIssuePayslips, useNeedsPrint, usePayslips, usePrint, usePrintBatches, usePrintList, usePublishDue } from './queries';
import { PayslipDrawer } from './PayslipDrawer';
import { PayslipStatusTag, ReversedTag } from './components';
import { PAYSLIPS_NS } from './i18n';

/** Payslips of an approved run (US-PAY-093..097): issue, publish, see, resend, and the print list and batches. */
export function PayslipsPage() {
  const { t } = useTranslation(PAYSLIPS_NS);
  const fb = useFeedback();
  const choice = useApprovedRunChoice();
  const issue = useIssuePayslips();
  const publish = usePublishDue();
  const canPrint = usePermission(P.PAYSLIP_PRINT);
  const runId = choice.runId;

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.PAYSLIP_SEND}>
            <Space>
              <ConfirmButton
                type="primary"
                icon={<SendOutlined />}
                disabled={!runId}
                loading={issue.isPending}
                title={t('action.issueConfirm')}
                description={t('action.issueHint')}
                onConfirm={async () => {
                  try {
                    const s = await issue.mutateAsync(runId as UUID);
                    fb.done(t('action.issueDone', { ...s }));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('action.issue')}
              </ConfirmButton>
              <ConfirmButton
                loading={publish.isPending}
                title={t('action.publishDueConfirm')}
                onConfirm={async () => {
                  try {
                    const s = await publish.mutateAsync();
                    fb.done(t('action.publishDueDone', { ...s }));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('action.publishDue')}
              </ConfirmButton>
            </Space>
          </PermissionGate>
        }
      >
        <ApprovedRunSelect aria-label={t('field.run')} placeholder={t('field.run')} style={{ width: 420 }} value={runId} onChange={choice.setRunId} />
      </PageHeader>
      {choice.loaded && !runId ? <Alert type="info" showIcon message={t('noRun')} /> : null}
      {runId ? (
        <Tabs
          destroyInactiveTabPane
          items={[
            { key: 'list', label: t('tab.payslips'), children: <PayslipList runId={runId} /> },
            ...(canPrint ? [{ key: 'print', label: t('tab.print'), children: <PrintTab runId={runId} /> }] : []),
          ]}
        />
      ) : null}
    </div>
  );
}

function PayslipList({ runId }: { runId: UUID }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  const { t: tc } = useTranslation();
  const q = usePayslips(runId);
  const [status, setStatus] = useState<string | undefined>();
  const [search, setSearch] = useState('');
  const [open, setOpen] = useState<UUID | null>(null);
  const s = search.trim().toLowerCase();
  const rows = (q.data ?? []).filter(
    (p) => (!status || p.status === status) && (!s || p.employeeNo.toLowerCase().includes(s) || p.fullName.toLowerCase().includes(s)),
  );
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear placeholder={t('searchEmployee')} style={{ width: 260 }} onChange={(e) => setSearch(e.target.value)} />
        <Select
          aria-label={tc('field.status')}
          placeholder={tc('field.status')}
          allowClear
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={PAYSLIP_STATUSES.map((x) => ({ value: x, label: t(`status.${x}`) }))}
        />
      </Space>
      <DataTable<Payslip>
        rowKey="id"
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('empty') }}
        columns={[
          {
            title: t('field.employeeNo'),
            dataIndex: 'employeeNo',
            render: (no: string, p) => (
              <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(p.id)}>
                {no}
              </Button>
            ),
          },
          { title: t('field.fullName'), dataIndex: 'fullName' },
          {
            title: tc('field.status'),
            dataIndex: 'status',
            render: (x: string, p) => (
              <>
                <PayslipStatusTag status={x} />
                <ReversedTag reversed={p.runReversed} />
              </>
            ),
          },
          { title: t('field.publishAt'), key: 'pub', render: (_, p) => formatDateTime(p.publishedAt ?? p.publishAt ?? null) },
          { title: t('field.firstViewedAt'), dataIndex: 'firstViewedAt', render: (v?: string | null) => formatDateTime(v ?? null) },
          { title: t('field.needsPrint'), dataIndex: 'needsPrint', render: (v: boolean) => <Flag on={v} /> },
          { title: t('field.net'), key: 'net', align: 'right', render: (_, p) => formatMoney(p.netAmount ?? p.content?.totals.net ?? null) },
        ]}
      />
      {open ? <PayslipDrawer id={open} onClose={() => setOpen(null)} /> : null}
    </>
  );
}

function PrintTab({ runId }: { runId: UUID }) {
  const { t } = useTranslation(PAYSLIPS_NS);
  const fb = useFeedback();
  const list = usePrintList(runId);
  const batches = usePrintBatches(runId);
  const print = usePrint();
  const mark = useNeedsPrint();
  const pdf = useBatchPdf();
  const toPrint = list.data ?? [];

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <ConfirmButton
          type="primary"
          icon={<PrinterOutlined />}
          disabled={toPrint.length === 0}
          loading={print.isPending}
          title={t('print.createConfirm', { count: toPrint.length })}
          onConfirm={async () => {
            try {
              const created = await print.mutateAsync(runId);
              fb.done(t('print.created', { count: created.length }));
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          {t('print.create')}
        </ConfirmButton>
      </Space>
      <DataTable<Payslip>
        rowKey="id"
        data={toPrint}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('print.empty') }}
        title={() => t('print.listTitle')}
        columns={[
          { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: t('field.fullName'), dataIndex: 'fullName' },
          {
            title: '',
            key: 'unmark',
            align: 'right',
            render: (_, p) => (
              <Button
                size="small"
                onClick={async () => {
                  try {
                    await mark.mutateAsync({ id: p.id, needsPrint: false });
                    fb.saved();
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('print.unmark')}
              </Button>
            ),
          },
        ]}
      />
      <DataTable<PrintBatch>
        rowKey="id"
        style={{ marginTop: 16 }}
        data={batches.data}
        isLoading={batches.isLoading}
        error={batches.error}
        locale={{ emptyText: t('print.noBatches') }}
        title={() => t('print.batchesTitle')}
        columns={[
          { title: t('field.batchNo'), dataIndex: 'batchNo' },
          { title: t('field.payslipCount'), dataIndex: 'payslipCount', align: 'right' },
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: (v: string) => formatDateTime(v) },
          {
            title: '',
            key: 'pdf',
            align: 'right',
            render: (_, b) =>
              b.documentId ? (
                <Button
                  size="small"
                  icon={<FilePdfOutlined />}
                  onClick={async () => {
                    try {
                      openLink(await pdf.mutateAsync(b.id));
                    } catch (e) {
                      fb.failed(e);
                    }
                  }}
                >
                  {t('action.pdf')}
                </Button>
              ) : null,
          },
        ]}
      />
    </>
  );
}
