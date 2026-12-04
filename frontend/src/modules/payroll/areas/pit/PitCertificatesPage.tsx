import { useState } from 'react';
import { Button, Space, Tabs } from 'antd';
import { DownloadOutlined, FilePdfOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice, type StatutoryChoice } from '../../common';
import { pitApi, type Certificate, type CertificateSeries } from './api';
import { useCertificates, useCertificateSeries, usePitMutation } from './queries';
import { money, monthLabel, PitStatusTag } from './components';
import { CancelCertificateModal, IssueDrawer, SeriesModal } from './forms';
import { PIT_NS } from './i18n';

/** PIT withholding certificates (chứng từ khấu trừ thuế) and their number series. */
export function PitCertificatesPage() {
  const { t: tt } = useTranslation(PIT_NS);
  const choice = useStatutoryChoice();
  return (
    <div>
      <PageHeader title={tt('certificates.title')} subTitle={tt('certificates.subTitle')}>
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      <Tabs
        items={[
          { key: 'certificates', label: tt('certificates.tab'), children: <CertificatesTab choice={choice} /> },
          { key: 'series', label: tt('certificates.seriesTab'), children: <SeriesTab choice={choice} /> },
        ]}
      />
    </div>
  );
}

function CertificatesTab({ choice }: { choice: StatutoryChoice }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const list = useCertificates(choice.legalEntityId, choice.year);
  const series = useCertificateSeries(choice.legalEntityId);
  const xml = usePitMutation(pitApi.certificateXml);
  const pdf = usePitMutation(pitApi.generateCertificatePdf);
  const open = usePitMutation(async (id: string) => {
    const link = await pitApi.certificatePdf(id);
    window.open(link.url, '_blank', 'noopener');
  });
  const [issuing, setIssuing] = useState<{ replaces?: Certificate } | null>(null);
  const [cancelling, setCancelling] = useState<Certificate | null>(null);
  const error = xml.error ?? pdf.error ?? open.error;
  const hasSeries = (series.data ?? []).some((s) => s.status === 'ACTIVE');

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" icon={<PlusOutlined />} disabled={!choice.legalEntityId || !hasSeries} title={hasSeries ? undefined : tt('certificates.noSeries')} onClick={() => setIssuing({})}>
          {tt('certificates.issue')}
        </Button>
      </Space>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<Certificate>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        scroll={{ x: 1300 }}
        locale={{ emptyText: tt('certificates.empty') }}
        columns={[
          { title: tt('field.number'), dataIndex: 'number', fixed: 'left', render: (n: string) => <code>{n}</code> },
          { title: tt('field.issueDate'), dataIndex: 'issueDate', render: formatDate },
          { title: tt('field.payee'), key: 'payee', render: (_, c) => [c.employeeNo, c.recipientName].filter(Boolean).join(' – ') },
          { title: tt('field.months'), key: 'months', render: (_, c) => `${monthLabel(c.fromMonth)} – ${monthLabel(c.toMonth)}` },
          { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
          { title: tt('field.insurance'), dataIndex: 'siDeduction', align: 'right', render: money },
          { title: tt('field.pitWithheld'), dataIndex: 'pitWithheld', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, c) => (
              <Space wrap>
                <Button size="small" icon={<DownloadOutlined />} onClick={() => xml.mutate(c)}>
                  XML
                </Button>
                {c.pdfDocumentId ? (
                  <Button size="small" icon={<FilePdfOutlined />} onClick={() => open.mutate(c.id)}>
                    PDF
                  </Button>
                ) : c.status === 'ISSUED' ? (
                  <Button size="small" icon={<FilePdfOutlined />} loading={pdf.isPending && pdf.variables === c.id} onClick={() => void pdf.mutateAsync(c.id).then(() => fb.done(tt('certificates.pdfReady')), () => undefined)}>
                    {tt('certificates.makePdf')}
                  </Button>
                ) : null}
                {c.status === 'ISSUED' ? (
                  <>
                    <Button size="small" onClick={() => setIssuing({ replaces: c })}>
                      {tt('certificates.replace')}
                    </Button>
                    <Button size="small" danger onClick={() => setCancelling(c)}>
                      {tt('certificates.cancel')}
                    </Button>
                  </>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {issuing && choice.legalEntityId ? (
        <IssueDrawer legalEntityId={choice.legalEntityId} taxYear={choice.year} series={series.data ?? []} replaces={issuing.replaces} onClose={() => setIssuing(null)} />
      ) : null}
      {cancelling ? <CancelCertificateModal certificate={cancelling} onClose={() => setCancelling(null)} /> : null}
    </>
  );
}

function SeriesTab({ choice }: { choice: StatutoryChoice }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const list = useCertificateSeries(choice.legalEntityId);
  const close = usePitMutation(pitApi.closeSeries);
  const [creating, setCreating] = useState(false);
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button icon={<PlusOutlined />} disabled={!choice.legalEntityId} onClick={() => setCreating(true)}>
          {tt('certificates.newSeries')}
        </Button>
      </Space>
      {close.error ? <ProblemAlert error={close.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<CertificateSeries>
        rowKey="id"
        data={list.data ?? []}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('certificates.noSeries') }}
        columns={[
          { title: tt('field.templateCode'), dataIndex: 'templateCode', render: (c: string) => <code>{c}</code> },
          { title: tt('field.symbol'), dataIndex: 'symbol', render: (c: string) => <code>{c}</code> },
          { title: tt('certificates.lastNo'), dataIndex: 'lastNo', align: 'right' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, s) =>
              s.status === 'ACTIVE' ? (
                <ConfirmButton size="small" title={tt('certificates.closeSeriesConfirm')} onConfirm={() => close.mutateAsync(s.id).then(() => fb.done(tt('certificates.seriesClosed')))}>
                  {tt('certificates.closeSeries')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
      {creating && choice.legalEntityId ? <SeriesModal legalEntityId={choice.legalEntityId} onClose={() => setCreating(false)} /> : null}
    </>
  );
}
