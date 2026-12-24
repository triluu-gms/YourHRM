import { useState } from 'react';
import { Alert, Button, Drawer, Space, Table, Tag } from 'antd';
import { DownloadOutlined, FileAddOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { ApprovedRunSelect, downloadTo, useApprovedRunChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { BankFile, BankFileLine, Generation } from './api';
import { bankFilesApi } from './api';
import { useApproveFile, useBankFile, useBankFiles, useMarkSent } from './queries';
import { GenerateDrawer, MissingPayees } from './forms';
import { CashPayments, ReconciliationPanel } from './control';
import { BANK_NS } from './i18n';

/** Bank payment files of an approved run (US-PAY-100): generate per payer account, see, download, mark sent. */
export function BankFilesPage() {
  const { t } = useTranslation(BANK_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const choice = useApprovedRunChoice();
  const canGenerate = usePermission(P.BANKFILE_GENERATE);
  const canPay = usePermission(P.RUN_PAY);
  const canApprove = usePermission(P.BANKFILE_APPROVE);
  const files = useBankFiles(choice.runId);
  const markSent = useMarkSent();
  const approve = useApproveFile();
  const [generating, setGenerating] = useState(false);
  const [generation, setGeneration] = useState<Generation | null>(null);
  const [open, setOpen] = useState<UUID | null>(null);
  const run = choice.run;
  const rows = [...(files.data ?? [])].sort((a, b) => b.fileSeq - a.fileSeq);
  const live = rows.some((f) => f.status === 'GENERATED' || f.status === 'FINANCE_APPROVED');

  const download = async (f: BankFile) => {
    try {
      await downloadTo(bankFilesApi.contentPath(f.id), `${f.templateCode}-${f.fileSeq}.dat`);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('files.title')}
        subTitle={t('files.subTitle')}
        extra={
          canGenerate && run ? (
            <Button type="primary" icon={<FileAddOutlined />} onClick={() => setGenerating(true)}>
              {live ? t('generate.again') : t('generate.button')}
            </Button>
          ) : null
        }
      >
        <ApprovedRunSelect
          aria-label={t('field.run')}
          placeholder={t('field.run')}
          style={{ width: 420 }}
          value={choice.runId}
          onChange={(id) => {
            choice.setRunId(id);
            setGeneration(null);
          }}
        />
      </PageHeader>
      {choice.loaded && !run ? <Alert type="info" showIcon message={t('files.noRun')} /> : null}
      {generation ? <MissingPayees generation={generation} /> : null}
      {run ? (
        <DataTable<BankFile>
          data={rows}
          isLoading={files.isLoading}
          error={files.error}
          locale={{ emptyText: t('files.empty') }}
          columns={[
            {
              title: t('field.fileSeq'),
              dataIndex: 'fileSeq',
              render: (n: number, f) => (
                <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(f.id)}>
                  #{n}
                </Button>
              ),
            },
            { title: t('field.template'), key: 'tpl', render: (_, f) => `${f.templateCode} v${f.templateVersion}` },
            { title: t('field.transferScope'), dataIndex: 'transferScope', render: (s: string) => t(`scope.${s}`, { defaultValue: s }) },
            { title: t('field.payerAccount'), dataIndex: 'payerAccountMasked' },
            { title: t('field.paymentDate'), dataIndex: 'paymentDate', render: (d: string) => formatDate(d) },
            { title: t('field.lineCount'), dataIndex: 'lineCount', align: 'right' },
            { title: t('field.totalAmount'), dataIndex: 'totalAmount', align: 'right', render: (v: number) => formatMoney(v) },
            { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`fileStatus.${s}`, { defaultValue: s }) }} /> },
            {
              title: '',
              key: 'actions',
              align: 'right',
              render: (_, f) =>
                f.status === 'CANCELLED' ? null : (
                  <Space>
                    <Button size="small" icon={<DownloadOutlined />} onClick={() => void download(f)}>
                      {t('files.download')}
                    </Button>
                    {canApprove && f.status === 'GENERATED' ? (
                      <ConfirmButton
                        size="small"
                        title={t('files.approveConfirm')}
                        description={t('files.approveHint')}
                        onConfirm={async () => {
                          try {
                            await approve.mutateAsync({ id: f.id, version: f.version });
                            fb.done(t('files.approveDone'));
                          } catch (e) {
                            fb.failed(e);
                          }
                        }}
                      >
                        {t('files.approve')}
                      </ConfirmButton>
                    ) : null}
                    {canPay && (f.status === 'GENERATED' || f.status === 'FINANCE_APPROVED') ? (
                      <ConfirmButton
                        size="small"
                        title={t('files.sentConfirm')}
                        description={t('files.sentHint')}
                        onConfirm={async () => {
                          try {
                            await markSent.mutateAsync({ id: f.id, version: f.version });
                            fb.done(t('files.sentDone'));
                          } catch (e) {
                            fb.failed(e);
                          }
                        }}
                      >
                        {t('files.markSent')}
                      </ConfirmButton>
                    ) : null}
                  </Space>
                ),
            },
          ]}
        />
      ) : null}
      {run ? <CashPayments runId={run.id} /> : null}
      {generating && run ? (
        <GenerateDrawer
          run={run}
          reasonRequired={live}
          onClose={() => setGenerating(false)}
          onDone={(g) => {
            setGenerating(false);
            setGeneration(g);
            fb.done(t('generate.done', { count: g.files.length }));
          }}
        />
      ) : null}
      {open ? <FileDrawer id={open} onClose={() => setOpen(null)} /> : null}
    </div>
  );
}

function FileDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(BANK_NS);
  const q = useBankFile(id);
  const f = q.data?.file;
  return (
    <Drawer open width={960} onClose={onClose} title={f ? t('files.detailTitle', { seq: f.fileSeq, code: f.templateCode }) : t('files.title')}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {f ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.payerAccount'), value: f.payerAccountMasked },
              { label: t('field.paymentDate'), value: formatDate(f.paymentDate) },
              { label: t('field.totalAmount'), value: formatMoney(f.totalAmount) },
              { label: t('field.generationCount'), value: f.generationCount },
              { label: t('field.createdAt'), value: formatDateTime(f.createdAt) },
              { label: t('field.sentAt'), value: f.sentAt ? formatDateTime(f.sentAt) : null, hideEmpty: true },
              { label: t('field.financeApprovedAt'), value: f.financeApprovedAt ? formatDateTime(f.financeApprovedAt) : null, hideEmpty: true },
              { label: t('field.fileSha256'), value: f.fileSha256 ? <code style={{ fontSize: 11 }}>{f.fileSha256}</code> : null, hideEmpty: true },
            ]}
          />
          <Table<BankFileLine>
            size="small"
            rowKey="lineNo"
            pagination={{ pageSize: 50 }}
            dataSource={q.data?.lines ?? []}
            columns={[
              { title: '#', dataIndex: 'lineNo', width: 60 },
              { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
              { title: t('field.payeeName'), dataIndex: 'payeeName' },
              { title: t('field.bankCode'), dataIndex: 'bankCode' },
              { title: t('field.accountNo'), dataIndex: 'accountNoMasked' },
              { title: t('field.transferType'), dataIndex: 'transferType', render: (x: string) => <Tag>{t(`transferType.${x}`, { defaultValue: x })}</Tag> },
              { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
            ]}
          />
          <ReconciliationPanel file={f} />
        </>
      ) : null}
    </Drawer>
  );
}
