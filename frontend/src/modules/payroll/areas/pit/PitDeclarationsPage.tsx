import { useState } from 'react';
import { Alert, Button, DatePicker, Drawer, Modal, Space, Tag } from 'antd';
import { DownloadOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, ISO_DATE } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { pitApi, type Indicator, type PitDeclaration } from './api';
import { usePitDeclaration, usePitDeclarations, usePitMutation } from './queries';
import { money, monthLabel, NotesAlert, PitStatusTag } from './components';
import { SubmittedModal } from './forms';
import { PIT_NS } from './i18n';

const periodLabel = (d: PitDeclaration) =>
  d.periodType === 'QUARTER' ? `Q${Math.floor(Number(d.periodStart.slice(5, 7)) / 3) + 1}/${d.periodStart.slice(0, 4)}` : monthLabel(d.periodStart);

/** 05/KK-TNCN returns of a legal entity's year: generate, read the indicators, download the XML, mark submitted. */
export function PitDeclarationsPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const list = usePitDeclarations(choice.legalEntityId, choice.year);
  const [generating, setGenerating] = useState(false);
  const [viewing, setViewing] = useState<UUID | null>(null);
  const [submitting, setSubmitting] = useState<PitDeclaration | null>(null);
  const xml = usePitMutation(pitApi.declarationXml);
  const cancel = usePitMutation(pitApi.cancelDeclaration);
  const rows = [...(list.data ?? [])].sort((a, b) => b.periodStart.localeCompare(a.periodStart) || b.supplementSeq - a.supplementSeq);

  return (
    <div>
      <PageHeader
        title={tt('declarations.title')}
        subTitle={tt('declarations.subTitle')}
        extra={
          <Button type="primary" icon={<PlusOutlined />} disabled={!choice.legalEntityId} onClick={() => setGenerating(true)}>
            {tt('declarations.generate')}
          </Button>
        }
      >
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      {xml.error ? <ProblemAlert error={xml.error} style={{ marginBottom: 12 }} /> : null}
      {cancel.error ? <ProblemAlert error={cancel.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<PitDeclaration>
        rowKey="id"
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tt('declarations.empty') }}
        columns={[
          { title: tt('field.period'), key: 'period', render: (_, d) => periodLabel(d) },
          {
            title: tt('field.supplement'),
            dataIndex: 'supplementSeq',
            render: (n: number, d) => (
              <Space size={4}>
                {d.supplementary ? tt('declarations.supplementNo', { no: n }) : tt('declarations.original')}
                {d.triggerSource === 'PIT_RETRO' ? <Tag color="purple">{tt('declarations.fromRetro')}</Tag> : null}
              </Space>
            ),
          },
          { title: tt('field.headcount'), dataIndex: 'headcount', align: 'right' },
          { title: tt('field.taxable'), dataIndex: 'taxableTotal', align: 'right', render: money },
          { title: tt('field.pit'), dataIndex: 'pitTotal', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
          { title: tt('field.submissionRef'), dataIndex: 'submissionRef' },
          {
            title: '',
            key: 'actions',
            render: (_, d) => (
              <Space wrap>
                <Button size="small" onClick={() => setViewing(d.id)}>
                  {tt('action.view')}
                </Button>
                <Button size="small" icon={<DownloadOutlined />} disabled={d.status === 'CANCELLED'} onClick={() => xml.mutate(d)}>
                  XML
                </Button>
                {d.status === 'EXPORTED' ? (
                  <Button size="small" onClick={() => setSubmitting(d)}>
                    {tt('action.markSubmitted')}
                  </Button>
                ) : null}
                {d.status === 'GENERATED' || d.status === 'DRAFT' ? (
                  <ConfirmButton
                    size="small"
                    danger
                    title={tt('declarations.cancelConfirm')}
                    onConfirm={() => cancel.mutateAsync(d.id).then(() => fb.done(tt('declarations.cancelled')))}
                  >
                    {t('action.cancel')}
                  </ConfirmButton>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {generating && choice.legalEntityId ? <GenerateModal legalEntityId={choice.legalEntityId} year={choice.year} onClose={() => setGenerating(false)} /> : null}
      {viewing ? <DeclarationDrawer id={viewing} onClose={() => setViewing(null)} /> : null}
      {submitting ? (
        <SubmittedModal
          title={tt('submitted.title', { form: '05/KK-TNCN', period: periodLabel(submitting) })}
          onSubmit={(ref) => pitApi.declarationSubmitted(submitting.id, ref)}
          onClose={() => setSubmitting(null)}
        />
      ) : null}
    </div>
  );
}

function GenerateModal({ legalEntityId, year, onClose }: { legalEntityId: UUID; year: number; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [month, setMonth] = useState<Dayjs>(() => (dayjs().year() === year ? dayjs().subtract(1, 'month') : dayjs().year(year).month(11)).startOf('month'));
  const m = usePitMutation(() => pitApi.generateDeclaration(legalEntityId, month.format(ISO_DATE)));
  return (
    <Modal
      open
      title={tt('declarations.generateTitle')}
      okText={tt('declarations.generate')}
      cancelText={t('action.cancel')}
      confirmLoading={m.isPending}
      onCancel={onClose}
      onOk={() =>
        void m.mutateAsync(undefined).then(
          () => {
            fb.done(tt('declarations.generated'));
            onClose();
          },
          () => undefined,
        )
      }
    >
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <p>{tt('declarations.generateHint')}</p>
      <DatePicker picker="month" format="MM/YYYY" aria-label={tt('field.month')} allowClear={false} value={month} onChange={(d) => d && setMonth(d.startOf('month'))} />
    </Modal>
  );
}

function DeclarationDrawer({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const q = usePitDeclaration(id);
  const d = q.data;
  return (
    <Drawer open width={760} onClose={onClose} title={d ? `05/KK-TNCN · ${periodLabel(d)}` : ''}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {d ? (
        <>
          <DescriptionList
            size="small"
            column={2}
            items={[
              { label: tt('field.leTaxCode'), value: d.leTaxCode },
              { label: tt('field.taxAuthority'), value: d.taxAuthorityCode },
              { label: tt('field.formVersion'), value: d.formVersion },
              { label: t('field.status'), value: <PitStatusTag status={d.status} /> },
              { label: tt('field.exportedAt'), value: d.exportedAt ? formatDateTime(d.exportedAt) : null, hideEmpty: true },
              { label: tt('field.submissionRef'), value: d.submissionRef, hideEmpty: true },
            ]}
          />
          <div style={{ marginTop: 12 }}>
            <NotesAlert notes={d.notes} type="warning" />
          </div>
          {d.retro && d.retro.count > 0 ? (
            <Alert
              type="info"
              showIcon
              style={{ marginTop: 12 }}
              message={tt('declarations.retroTitle')}
              description={tt('declarations.retroBody', { count: d.retro.count, taxable: money(d.retro.taxableDelta), tax: money(d.retro.taxDelta) })}
            />
          ) : null}
          <IndicatorTable items={d.indicators} />
        </>
      ) : null}
    </Drawer>
  );
}

/** The [NN] indicators of a return form. */
export function IndicatorTable({ items }: { items: Indicator[] }) {
  const { t: tt } = useTranslation(PIT_NS);
  return (
    <DataTable<Indicator>
      rowKey="code"
      data={items}
      size="small"
      columns={[
        { title: tt('field.indicator'), dataIndex: 'code', width: 90, render: (c: string) => <code>[{c}]</code> },
        { title: tt('field.description'), dataIndex: 'name' },
        { title: tt('field.value'), dataIndex: 'value', align: 'right', render: (v: number | null) => (v == null ? null : v.toLocaleString('vi-VN')) },
      ]}
    />
  );
}
