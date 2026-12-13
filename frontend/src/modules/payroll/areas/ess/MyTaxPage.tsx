import { useState } from 'react';
import { Alert, Button, Card, Col, Descriptions, Form, Modal, Radio, Row, Select, Space, Statistic, Table, Tabs, Tag, Typography } from 'antd';
import { FilePdfOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { openLink, runMonth } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { OTHER_INCOME, type Commitment, type PitCertificate, type YtdMonth } from './api';
import {
  useCertificatePdf,
  useCertificates,
  useCommitments,
  useDecideFinalisation,
  useDependantDeductions,
  useFinalisation,
  useIncomeSummary,
  useSubmitCommitment,
  useWithdrawFinalisation,
} from './queries';
import { EmploymentBar, useEssEmployment } from './shared';
import { returnHere, StepUpProblem } from './StepUp';
import { PAY_ESS_NS } from './i18n';

const money = (v: number | null | undefined) => (v == null ? '' : formatMoney(v));

/**
 * "My tax" (US-PAY-098, US-PAY-076, US-PAY-079): income and PIT of the year, dependant deductions, withholding
 * certificates, the 08/CK commitment and the PIT finalisation authorisation.
 */
export function MyTaxPage() {
  const { t } = useTranslation(PAY_ESS_NS);
  const choice = useEssEmployment();
  const current = new Date().getFullYear();
  // back from a step-up login (BR-PAY-104): reopen the tab and year the employee was on
  const back = new URLSearchParams(window.location.search);
  const backYear = Number(back.get('year'));
  const [year, setYear] = useState(backYear >= current - 3 && backYear <= current ? backYear : current);
  const id = choice.employmentId;
  return (
    <div>
      <PageHeader
        title={t('tax.title')}
        subTitle={t('tax.subTitle')}
        extra={
          <Space wrap>
            <EmploymentBar choice={choice} />
            <Select<number>
              aria-label={t('tax.year')}
              style={{ width: 110 }}
              value={year}
              onChange={setYear}
              options={[0, 1, 2, 3].map((d) => ({ value: current - d, label: String(current - d) }))}
            />
          </Space>
        }
      />
      {id ? (
        <Tabs
          destroyInactiveTabPane
          defaultActiveKey={back.get('tab') ?? undefined}
          items={[
            { key: 'income', label: t('tax.tab.income'), children: <IncomeTab employmentId={id} year={year} /> },
            { key: 'dependants', label: t('tax.tab.dependants'), children: <DependantsTab employmentId={id} year={year} /> },
            { key: 'certificates', label: t('tax.tab.certificates'), children: <CertificatesTab employmentId={id} year={year} /> },
            { key: 'commitment', label: t('tax.tab.commitment'), children: <CommitmentTab employmentId={id} year={year} /> },
            { key: 'finalisation', label: t('tax.tab.finalisation'), children: <FinalisationTab employmentId={id} year={year} /> },
          ]}
        />
      ) : null}
    </div>
  );
}

function IncomeTab({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const q = useIncomeSummary(employmentId, year);
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!q.data) return null;
  const s = q.data.statement;
  const f = q.data.finalisation;
  return (
    <>
      <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
        {(
          [
            ['taxable', s.taxable],
            ['insurance', s.insurance],
            ['familyDeduction', s.familyDeduction],
            ['pit', s.pit],
          ] as const
        ).map(([k, v]) => (
          <Col key={k} xs={12} md={6}>
            <Card size="small">
              <Statistic title={t(`income.${k}`)} value={v} formatter={(x) => money(Number(x))} />
            </Card>
          </Col>
        ))}
      </Row>
      {f ? (
        <Descriptions
          bordered
          size="small"
          title={t('income.finalisation')}
          style={{ marginBottom: 16 }}
          items={[
            { key: 'due', label: t('income.pitDue'), children: money(f.pitDue) },
            { key: 'withheld', label: t('income.pitWithheld'), children: money(f.pitWithheld) },
            { key: 'refund', label: t('income.refund'), children: money(f.refund) },
            { key: 'payable', label: t('income.payable'), children: money(f.payable) },
          ]}
        />
      ) : null}
      <Table<YtdMonth>
        size="small"
        rowKey={(m) => `${m.taxMonth}-${m.source}`}
        pagination={false}
        dataSource={s.months}
        locale={{ emptyText: t('income.empty') }}
        columns={[
          { title: t('field.month'), dataIndex: 'taxMonth', render: (d: string) => runMonth(d) },
          { title: t('income.taxable'), dataIndex: 'taxable', align: 'right', render: money },
          { title: t('income.insurance'), dataIndex: 'insurance', align: 'right', render: money },
          { title: t('income.familyDeduction'), dataIndex: 'familyDeduction', align: 'right', render: money },
          { title: t('income.assessable'), dataIndex: 'assessable', align: 'right', render: money },
          { title: t('income.pit'), dataIndex: 'pit', align: 'right', render: money },
        ]}
      />
    </>
  );
}

function DependantsTab({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const q = useDependantDeductions(employmentId, year);
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!q.data) return null;
  const d = q.data;
  return (
    <>
      <Typography.Paragraph>{t('dependants.summary', { self: money(d.selfDeduction), dependants: money(d.dependantDeduction) })}</Typography.Paragraph>
      <Table
        size="small"
        rowKey="taxMonth"
        pagination={false}
        dataSource={d.months}
        locale={{ emptyText: t('income.empty') }}
        columns={[
          { title: t('field.month'), dataIndex: 'taxMonth', render: (m: string) => runMonth(m) },
          { title: t('dependants.applied'), dataIndex: 'familyApplied', render: (v: boolean) => (v ? <Tag color="green">{t('yes')}</Tag> : <Tag>{t('no')}</Tag>) },
          { title: t('dependants.count'), dataIndex: 'dependants', align: 'right' },
          { title: t('dependants.self'), dataIndex: 'selfDeduction', align: 'right', render: money },
          { title: t('dependants.dependant'), dataIndex: 'dependantDeduction', align: 'right', render: money },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('dependants.claims')}
      </Typography.Title>
      <Table
        size="small"
        rowKey="dependantId"
        pagination={false}
        dataSource={d.claims}
        locale={{ emptyText: t('dependants.noClaims') }}
        columns={[
          { title: t('dependants.relationship'), dataIndex: 'relationshipCode', render: (c: string) => t(`relationship.${c}`, { defaultValue: c }) },
          { title: t('dependants.from'), dataIndex: 'fromMonth', render: (m: string) => runMonth(m) },
          { title: t('dependants.to'), dataIndex: 'toMonth', render: (m?: string | null) => (m ? runMonth(m) : '…') },
        ]}
      />
      <Typography.Paragraph type="secondary" style={{ marginTop: 12 }}>
        {t('dependants.hint')}
      </Typography.Paragraph>
    </>
  );
}

function CertificatesTab({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const q = useCertificates(employmentId);
  const pdf = useCertificatePdf();
  const rows = (q.data ?? []).filter((c) => c.taxYear === year);
  return (
    <DataTable<PitCertificate>
      data={rows}
      isLoading={q.isLoading}
      error={q.error}
      locale={{ emptyText: t('certificates.empty') }}
      columns={[
        { title: t('certificates.number'), key: 'no', render: (_, c) => `${c.symbol ? `${c.symbol} ` : ''}${c.number}` },
        { title: t('certificates.issueDate'), dataIndex: 'issueDate', render: (d: string) => formatDate(d) },
        { title: t('certificates.months'), key: 'months', render: (_, c) => `${runMonth(c.fromMonth)} – ${runMonth(c.toMonth)}` },
        { title: t('income.taxable'), dataIndex: 'taxable', align: 'right', render: money },
        { title: t('certificates.withheld'), dataIndex: 'pitWithheld', align: 'right', render: money },
        { title: t('certificates.status'), dataIndex: 'status', render: (s: string) => t(`certificateStatus.${s}`, { defaultValue: s }) },
        {
          title: '',
          key: 'pdf',
          align: 'right',
          render: (_, c) =>
            c.pdfDocumentId ? (
              <Button
                size="small"
                icon={<FilePdfOutlined />}
                onClick={async () => {
                  try {
                    openLink(await pdf.mutateAsync(c.id));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                PDF
              </Button>
            ) : null,
        },
      ]}
    />
  );
}

function CommitmentTab({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const canSubmit = usePermission(P.PIT_SUBMIT_SELF);
  const q = useCommitments(employmentId, year);
  const submit = useSubmitCommitment();
  const [form] = Form.useForm<{ estimatedIncome: number }>();
  const valid = (q.data ?? []).find((c) => c.status === 'VALID');

  const send = async () => {
    let v: { estimatedIncome: number };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await submit.mutateAsync({ employmentId, taxYear: year, estimatedIncome: v.estimatedIncome });
      fb.done(t('commitment.submitted'));
      form.resetFields();
    } catch {
      // shown below
    }
  };

  return (
    <>
      <Typography.Paragraph>{t('commitment.hint')}</Typography.Paragraph>
      <DataTable<Commitment>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('commitment.empty') }}
        columns={[
          { title: t('commitment.estimate'), dataIndex: 'estimatedIncome', align: 'right', render: money },
          { title: t('commitment.status'), dataIndex: 'status', render: (s: string) => <Tag color={s === 'VALID' ? 'green' : s === 'EXCEEDED' ? 'red' : 'default'}>{t(`commitmentStatus.${s}`, { defaultValue: s })}</Tag> },
          { title: t('commitment.submittedAt'), dataIndex: 'submittedAt', render: (v?: string | null) => formatDateTime(v ?? null) },
          { title: t('commitment.via'), dataIndex: 'submittedVia', render: (v: string) => t(`via.${v}`, { defaultValue: v }) },
        ]}
      />
      {canSubmit && !valid ? (
        <Form form={form} layout="inline" style={{ marginTop: 16 }}>
          <Form.Item name="estimatedIncome" label={t('commitment.estimate')} rules={[{ required: true, message: t('commitment.estimateRequired') }]}>
            <MoneyInput min={0} style={{ width: 220 }} />
          </Form.Item>
          <ConfirmButton type="primary" loading={submit.isPending} title={t('commitment.confirm', { year })} description={t('commitment.confirmHint')} onConfirm={send}>
            {t('commitment.submit')}
          </ConfirmButton>
        </Form>
      ) : null}
      {submit.error ? <ProblemAlert error={submit.error} style={{ marginTop: 12 }} /> : null}
    </>
  );
}

function FinalisationTab({ employmentId, year }: { employmentId: UUID; year: number }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const canSubmit = usePermission(P.PIT_SUBMIT_SELF);
  const q = useFinalisation(employmentId, year);
  const decide = useDecideFinalisation();
  const withdraw = useWithdrawFinalisation();
  const [authorising, setAuthorising] = useState(false);
  const a = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!a) return null;

  return (
    <>
      <Descriptions
        bordered
        size="small"
        column={1}
        style={{ marginBottom: 16 }}
        items={[
          { key: 'eligible', label: t('finalisation.eligible'), children: a.eligible ? <Tag color="green">{t('yes')}</Tag> : <Tag color="red">{t('no')}</Tag> },
          ...(a.reasons.length
            ? [{ key: 'reasons', label: t('finalisation.reasons'), children: <ul style={{ margin: 0, paddingLeft: 18 }}>{a.reasons.map((r) => <li key={r}>{t(`reason.${r}`, { defaultValue: r })}</li>)}</ul> }]
            : []),
          { key: 'status', label: t('finalisation.status'), children: t(`authStatus.${a.status}`, { defaultValue: a.status }) },
          ...(a.signedAt ? [{ key: 'signed', label: t('finalisation.signedAt'), children: `${formatDateTime(a.signedAt)} · ${t(`via.${a.signedVia ?? ''}`, { defaultValue: a.signedVia ?? '' })}` }] : []),
          ...(a.otherIncomeDeclaration ? [{ key: 'other', label: t('finalisation.otherIncome'), children: t(`otherIncome.${a.otherIncomeDeclaration}`, { defaultValue: a.otherIncomeDeclaration }) }] : []),
        ]}
      />
      {canSubmit && a.eligible && a.status === 'PENDING' ? (
        <Space>
          <Button type="primary" onClick={() => setAuthorising(true)}>
            {t('finalisation.authorise')}
          </Button>
          <ConfirmButton
            title={t('finalisation.declineConfirm')}
            onConfirm={async () => {
              try {
                await decide.mutateAsync({ employmentId, taxYear: year, decision: 'DECLINE' });
                fb.done(t('finalisation.declined'));
              } catch (e) {
                fb.failed(e);
              }
            }}
          >
            {t('finalisation.decline')}
          </ConfirmButton>
        </Space>
      ) : null}
      {canSubmit && a.status === 'AUTHORISED' ? (
        <ConfirmButton
          danger
          title={t('finalisation.withdrawConfirm')}
          onConfirm={async () => {
            try {
              await withdraw.mutateAsync({ employmentId, taxYear: year });
              fb.done(t('finalisation.withdrawn'));
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          {t('finalisation.withdraw')}
        </ConfirmButton>
      ) : null}
      {authorising ? <AuthoriseModal employmentId={employmentId} year={year} onClose={() => setAuthorising(false)} /> : null}
    </>
  );
}

/** Authorising asks for the other-income declaration; the backend also wants a step-up authentication. */
function AuthoriseModal({ employmentId, year, onClose }: { employmentId: UUID; year: number; onClose: () => void }) {
  const { t } = useTranslation(PAY_ESS_NS);
  const fb = useFeedback();
  const decide = useDecideFinalisation();
  const [form] = Form.useForm<{ otherIncome: string }>();
  return (
    <Modal
      open
      title={t('finalisation.authoriseTitle', { year })}
      okText={t('finalisation.authorise')}
      okButtonProps={{ loading: decide.isPending }}
      onCancel={onClose}
      onOk={async () => {
        let v: { otherIncome: string };
        try {
          v = await form.validateFields();
        } catch {
          return;
        }
        try {
          await decide.mutateAsync({ employmentId, taxYear: year, decision: 'AUTHORISE', otherIncome: v.otherIncome });
          fb.done(t('finalisation.authorised'));
          onClose();
        } catch {
          // shown in the modal
        }
      }}
    >
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('finalisation.authoriseHint')} />
      {decide.error ? (
        <StepUpProblem error={decide.error} returnTo={returnHere({ tab: 'finalisation', year: String(year) })} style={{ marginBottom: 12 }} />
      ) : null}
      <Form form={form} layout="vertical">
        <Form.Item name="otherIncome" label={t('finalisation.otherIncome')} rules={[{ required: true, message: t('finalisation.otherIncomeRequired') }]}>
          <Radio.Group style={{ display: 'flex', flexDirection: 'column', gap: 8 }} options={OTHER_INCOME.map((o) => ({ value: o, label: t(`otherIncome.${o}`) }))} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
