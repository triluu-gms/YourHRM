import { useState } from 'react';
import { Alert, Button, Card, Col, Empty, Row, Space, Statistic, Tabs, Tag, Typography } from 'antd';
import { CalculatorOutlined, DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { pitApi, type Finalisation, type FinalisationLine } from './api';
import { useFinalisation, usePitMutation, useQttReturn } from './queries';
import { money, monthLabel, NotesAlert, PitStatusTag } from './components';
import { LineAdjustModal, SubmittedModal } from './forms';
import { IndicatorTable } from './PitDeclarationsPage';
import { PIT_NS } from './i18n';

const RECALCULABLE = ['DRAFT', 'CALCULATED', 'CANCELLED', 'EXPORTED', 'SUBMITTED'];

/** The employer's annual PIT finalisation 05/QTT-TNCN for the authorising employees: calculate, approve, file. */
export function PitFinalisationPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice({ year: new Date().getFullYear() - 1 });
  const q = useFinalisation(choice.legalEntityId, choice.year);
  const f = q.data;
  const calculate = usePitMutation(() => pitApi.calculateFinalisation(choice.legalEntityId as string, choice.year));
  const approve = usePitMutation(pitApi.approveFinalisation);
  const cancel = usePitMutation(pitApi.cancelFinalisation);
  const xml = usePitMutation(pitApi.finalisationXml);
  const [submitting, setSubmitting] = useState(false);
  const error = calculate.error ?? approve.error ?? cancel.error ?? xml.error;
  const supplementary = f && (f.status === 'EXPORTED' || f.status === 'SUBMITTED');

  const actions = (
    <Space wrap>
      {!f || RECALCULABLE.includes(f.status) ? (
        <ConfirmButton
          type={f ? 'default' : 'primary'}
          icon={<CalculatorOutlined />}
          disabled={!choice.legalEntityId}
          loading={calculate.isPending}
          title={supplementary ? tt('finalisation.supplementConfirm') : tt('finalisation.calculateConfirm')}
          onConfirm={() => calculate.mutateAsync(undefined).then(() => fb.done(tt('finalisation.calculated')))}
        >
          {supplementary ? tt('finalisation.supplement') : f && f.status !== 'CANCELLED' ? tt('finalisation.recalculate') : tt('finalisation.calculate')}
        </ConfirmButton>
      ) : null}
      {f?.status === 'CALCULATED' ? (
        <ConfirmButton type="primary" loading={approve.isPending} title={tt('finalisation.approveConfirm')} onConfirm={() => approve.mutateAsync(f.id).then(() => fb.done(tt('finalisation.approved')))}>
          {tt('action.approve')}
        </ConfirmButton>
      ) : null}
      {f && ['APPROVED', 'EXPORTED', 'SUBMITTED'].includes(f.status) ? (
        <Button icon={<DownloadOutlined />} loading={xml.isPending} onClick={() => xml.mutate(f)}>
          {tt('finalisation.xml')}
        </Button>
      ) : null}
      {f?.status === 'EXPORTED' ? <Button onClick={() => setSubmitting(true)}>{tt('action.markSubmitted')}</Button> : null}
      {f && (f.status === 'CALCULATED' || f.status === 'APPROVED') ? (
        <ConfirmButton danger loading={cancel.isPending} title={tt('finalisation.cancelConfirm')} onConfirm={() => cancel.mutateAsync(f.id).then(() => fb.done(tt('finalisation.cancelled')))}>
          {t('action.cancel')}
        </ConfirmButton>
      ) : null}
    </Space>
  );

  return (
    <div>
      <PageHeader title={tt('finalisation.title')} subTitle={tt('finalisation.subTitle')} extra={actions}>
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.isSuccess && !f ? <Empty description={tt('finalisation.none', { year: choice.year })} /> : null}
      {f ? <FinalisationView f={f} /> : null}
      {submitting && f ? (
        <SubmittedModal title={tt('submitted.title', { form: '05/QTT-TNCN', period: String(f.taxYear) })} onSubmit={(ref) => pitApi.finalisationSubmitted(f.id, ref)} onClose={() => setSubmitting(false)} />
      ) : null}
    </div>
  );
}

function FinalisationView({ f }: { f: Finalisation }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const [tab, setTab] = useState('lines');
  const [adjusting, setAdjusting] = useState<FinalisationLine | null>(null);
  const stat = (key: string, v?: number | null) => (
    <Col xs={12} md={6}>
      <Card size="small">
        <Statistic title={tt(`field.${key}`)} value={v ?? '–'} formatter={(x) => (typeof x === 'number' ? formatMoney(x) : String(x))} />
      </Card>
    </Col>
  );
  return (
    <>
      <DescriptionList
        size="small"
        column={3}
        style={{ marginBottom: 12 }}
        items={[
          { label: t('field.status'), value: <PitStatusTag status={f.status} /> },
          { label: tt('field.supplement'), value: f.supplementary ? tt('declarations.supplementNo', { no: f.supplementSeq }) : tt('declarations.original') },
          { label: tt('field.employees'), value: f.employees },
          { label: tt('field.leTaxCode'), value: f.leTaxCode },
          { label: tt('field.taxAuthority'), value: f.taxAuthorityCode },
          { label: tt('field.calculatedAt'), value: f.calculatedAt ? formatDateTime(f.calculatedAt) : null, hideEmpty: true },
          { label: tt('field.approvedAt'), value: f.approvedAt ? formatDateTime(f.approvedAt) : null, hideEmpty: true },
          { label: tt('field.exportedAt'), value: f.exportedAt ? formatDateTime(f.exportedAt) : null, hideEmpty: true },
          { label: tt('field.submissionRef'), value: f.submissionRef, hideEmpty: true },
        ]}
      />
      <Row gutter={[12, 12]} style={{ marginBottom: 12 }}>
        {stat('pitDue', f.pitDueTotal)}
        {stat('pitWithheld', f.pitWithheldTotal)}
        {stat('refund', f.refundTotal)}
        {stat('payable', f.payableTotal)}
      </Row>
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          {
            key: 'lines',
            label: tt('finalisation.lines'),
            children: (
              <DataTable<FinalisationLine>
                rowKey="id"
                data={f.lines}
                scroll={{ x: 1500 }}
                locale={{ emptyText: tt('finalisation.noLines') }}
                expandable={{
                  rowExpandable: (l) => l.notes.length > 0 || l.missingMonths.length > 0,
                  expandedRowRender: (l) => (
                    <>
                      {l.missingMonths.length > 0 ? (
                        <Typography.Paragraph type="warning">{tt('finalisation.missingMonths', { months: l.missingMonths.map(monthLabel).join(', ') })}</Typography.Paragraph>
                      ) : null}
                      <NotesAlert notes={l.notes} />
                    </>
                  ),
                }}
                columns={[
                  { title: tt('field.annex'), dataIndex: 'annexCode', fixed: 'left', render: (c: string) => <Tag>{c.replace('_', '-')}</Tag> },
                  { title: tt('field.employeeNo'), dataIndex: 'employeeNo' },
                  { title: tt('field.fullName'), dataIndex: 'fullName' },
                  { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
                  { title: tt('field.insurance'), dataIndex: 'siDeduction', align: 'right', render: money },
                  { title: tt('field.familyDeduction'), dataIndex: 'familyDeduction', align: 'right', render: money },
                  { title: tt('field.assessable'), dataIndex: 'assessable', align: 'right', render: money },
                  { title: tt('field.pitDue'), dataIndex: 'pitDue', align: 'right', render: money },
                  { title: tt('field.pitWithheld'), dataIndex: 'pitWithheld', align: 'right', render: money },
                  { title: tt('field.refund'), dataIndex: 'refund', align: 'right', render: money },
                  { title: tt('field.payable'), dataIndex: 'payable', align: 'right', render: money },
                  {
                    title: tt('field.adjustment'),
                    key: 'adj',
                    render: (_, l) =>
                      l.adjustmentStatus && l.adjustmentStatus !== 'NONE' ? (
                        <Space>
                          <PitStatusTag status={l.adjustmentStatus} />
                          {l.adjustmentStatus === 'PENDING' ? (
                            <Button size="small" onClick={() => setAdjusting(l)}>
                              {tt('finalisation.settle')}
                            </Button>
                          ) : null}
                        </Space>
                      ) : null,
                  },
                ]}
              />
            ),
          },
          { key: 'return', label: tt('finalisation.return'), children: <ReturnTab f={f} active={tab === 'return'} /> },
        ]}
      />
      {adjusting ? <LineAdjustModal line={adjusting} onClose={() => setAdjusting(null)} /> : null}
    </>
  );
}

function ReturnTab({ f, active }: { f: Finalisation; active: boolean }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const q = useQttReturn(f.id, active);
  const r = q.data;
  const rec = r?.reconciliation;
  return (
    <>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {r ? (
        <>
          <NotesAlert notes={r.notes} type="warning" />
          {rec ? (
            <Alert
              type={rec.matches ? 'success' : 'warning'}
              showIcon
              style={{ marginBottom: 12 }}
              message={rec.matches ? tt('finalisation.reconMatches') : tt('finalisation.reconDiffers')}
              description={
                <DescriptionList
                  size="small"
                  column={3}
                  items={[
                    { label: tt('finalisation.qttTaxable'), value: money(rec.qttTaxable) },
                    { label: tt('finalisation.kkTaxable'), value: money(rec.kkTaxable) },
                    { label: tt('finalisation.difference'), value: money(rec.taxableDifference) },
                    { label: tt('finalisation.qttPit'), value: money(rec.qttPit) },
                    { label: tt('finalisation.kkPit'), value: money(rec.kkPit) },
                    { label: tt('finalisation.difference'), value: money(rec.pitDifference) },
                    {
                      label: tt('finalisation.monthsWithoutReturn'),
                      value: rec.monthsWithoutReturn.length > 0 ? rec.monthsWithoutReturn.map(monthLabel).join(', ') : null,
                      hideEmpty: true,
                      span: 3,
                    },
                  ]}
                />
              }
            />
          ) : null}
          <IndicatorTable items={r.indicators} />
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {tt('finalisation.monthlyReturns')}
          </Typography.Title>
          <DataTable
            rowKey="declarationId"
            data={r.returns}
            pagination={false}
            size="small"
            columns={[
              { title: tt('field.period'), dataIndex: 'periodStart', render: monthLabel },
              { title: tt('field.supplement'), dataIndex: 'supplementSeq' },
              { title: t('field.status'), dataIndex: 'status', render: (s: string) => <PitStatusTag status={s} /> },
              { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
              { title: tt('field.pit'), dataIndex: 'pit', align: 'right', render: money },
            ]}
          />
        </>
      ) : null}
    </>
  );
}
