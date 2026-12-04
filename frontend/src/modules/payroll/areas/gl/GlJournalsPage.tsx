import { useState } from 'react';
import { Alert, Button, Drawer, Space } from 'antd';
import { FileExcelOutlined, FileTextOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { ApprovedRunSelect, downloadTo, iso, runMonth, useApprovedRunChoice } from '../../common';
import { glApi, type JournalView } from './api';
import { useGenerateJournal, useJournal, useJournals, useRefreshJournals } from './queries';
import { GenerateJournalModal } from './forms';
import { JournalLines } from './components';
import { GL_NS } from './i18n';

/** The GL journal of an approved run and its export (US-PAY-102). */
export function GlJournalsPage() {
  const { t } = useTranslation(GL_NS);
  const fb = useFeedback();
  const choice = useApprovedRunChoice();
  const journals = useJournals(choice.runId);
  const generate = useGenerateJournal();
  const [asking, setAsking] = useState(false);
  const [open, setOpen] = useState<UUID | null>(null);
  const run = choice.run;
  const rows = [...(journals.data ?? [])].sort((a, b) => b.createdAt.localeCompare(a.createdAt));
  const exported = rows.some((j) => j.status === 'EXPORTED');

  return (
    <div>
      <PageHeader
        title={t('journals.title')}
        subTitle={t('journals.subTitle')}
        extra={
          run && !exported ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setAsking(true)}>
              {rows.length > 0 ? t('journal.regenerate') : t('journal.generate')}
            </Button>
          ) : null
        }
      >
        <ApprovedRunSelect aria-label={t('field.run')} placeholder={t('field.run')} style={{ width: 420 }} value={choice.runId} onChange={choice.setRunId} />
      </PageHeader>
      {choice.loaded && !run ? <Alert type="info" showIcon message={t('journals.noRun')} /> : null}
      {exported ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('journals.exportedHint')} /> : null}
      {run ? (
        <DataTable<JournalView>
          data={rows}
          isLoading={journals.isLoading}
          error={journals.error}
          locale={{ emptyText: t('journals.empty') }}
          columns={[
            {
              title: t('field.journalNo'),
              dataIndex: 'journalNo',
              render: (no: string, j) => (
                <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(j.id)}>
                  {no}
                </Button>
              ),
            },
            { title: t('field.postingDate'), dataIndex: 'postingDate', render: (d: string) => formatDate(d) },
            { title: t('field.month'), dataIndex: 'periodMonth', render: (d: string) => runMonth(d) },
            { title: t('field.debit'), dataIndex: 'totalDebit', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.credit'), dataIndex: 'totalCredit', align: 'right', render: (v: number) => formatMoney(v) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`journalStatus.${s}`, { defaultValue: s }) }} /> },
            { title: t('field.exportedAt'), key: 'exp', render: (_, j) => (j.exportedAt ? `${formatDateTime(j.exportedAt)} · ${j.exportFormat ?? ''}` : '') },
          ]}
        />
      ) : null}
      {asking && run ? (
        <GenerateJournalModal
          defaultDate={dayjs(run.periodMonth).endOf('month')}
          onClose={() => setAsking(false)}
          onSubmit={async (d) => {
            try {
              const j = await generate.mutateAsync({ runId: run.id, postingDate: iso(d) });
              fb.done(t('journal.generated', { no: j.journal.journalNo }));
              setOpen(j.journal.id);
            } catch (e) {
              fb.failed(e);
              throw e;
            }
          }}
        />
      ) : null}
      {open ? <JournalDrawer id={open} onClose={() => setOpen(null)} /> : null}
    </div>
  );
}

function JournalDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t, i18n } = useTranslation(GL_NS);
  const fb = useFeedback();
  const q = useJournal(id);
  const refresh = useRefreshJournals();
  const j = q.data?.journal;

  const exportAs = async (format: 'CSV' | 'XLSX', lang?: string) => {
    if (!j) return;
    try {
      await downloadTo(glApi.filePath(id), `${j.journalNo}.${format.toLowerCase()}`, { format, lang });
      refresh();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Drawer
      open
      width={1080}
      onClose={onClose}
      title={j ? t('journal.detailTitle', { no: j.journalNo }) : t('journals.title')}
      extra={
        j && j.status !== 'CANCELLED' ? (
          <Space>
            <Button icon={<FileTextOutlined />} onClick={() => void exportAs('CSV')}>
              {t('journal.exportCsv')}
            </Button>
            <Button icon={<FileExcelOutlined />} onClick={() => void exportAs('XLSX', i18n.language.startsWith('en') ? 'en' : 'vi')}>
              {t('journal.exportXlsx')}
            </Button>
          </Space>
        ) : null
      }
    >
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {j ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.postingDate'), value: formatDate(j.postingDate) },
              { label: t('field.month'), value: runMonth(j.periodMonth) },
              { label: t('field.status'), value: t(`journalStatus.${j.status}`, { defaultValue: j.status }) },
              { label: t('field.exportedAt'), value: j.exportedAt ? formatDateTime(j.exportedAt) : null, hideEmpty: true },
            ]}
          />
          <JournalLines lines={q.data?.lines ?? []} totalDebit={j.totalDebit} totalCredit={j.totalCredit} />
        </>
      ) : null}
    </Drawer>
  );
}
