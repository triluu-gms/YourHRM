import { useState } from 'react';
import { Link } from '@tanstack/react-router';
import { Alert, Button, Card, Checkbox, DatePicker, Empty, Form, Input, Modal, Space, Tabs, Tag, Typography } from 'antd';
import { ImportOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, EmployeeName, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { LegalEntitySelect, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { OPENING_IMPORT_TYPES, type EmployeeIssues, type OpeningReport, type OpeningTotal } from './api';
import { useComparisonElements, useOpeningReport, useSignOffOpening } from './queries';
import { GOLIVE_NS } from './i18n';

const monthLabel = (iso: string) => (iso.length >= 7 ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : iso);

/**
 * Payroll opening balances (US-PAY-106/108, BR-PAY-122): the control totals and per-employee differences of what was
 * loaded before the go-live month, the sign-off by the customer's C&B lead, and the comparison-run column mapping.
 * The loads themselves are Core import jobs (OB_YTD_PAYROLL, OB_SI_HISTORY, OB_LOAN).
 */
export function OpeningBalancesPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const choice = useStatutoryChoice();
  const types = OPENING_IMPORT_TYPES.join(', ');
  return (
    <div>
      <PageHeader
        title={t('opening.title')}
        subTitle={t('opening.subTitle')}
        extra={
          <Link to="/core/imports" title={t('opening.importHint', { types })}>
            <Button icon={<ImportOutlined />}>{t('opening.import')}</Button>
          </Link>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect
          aria-label={t('field.legalEntity')}
          placeholder={t('field.legalEntity')}
          allowClear={false}
          style={{ width: 280 }}
          value={choice.legalEntityId}
          onChange={choice.setLegalEntityId}
        />
        <DatePicker
          picker="month"
          format="MM/YYYY"
          aria-label={t('field.goLiveMonth')}
          placeholder={t('field.goLiveMonth')}
          allowClear={false}
          value={choice.month}
          onChange={(d) => d && choice.setMonth(d)}
        />
      </Space>
      {!choice.legalEntityId ? (
        <Empty description={t('opening.pickEntity')} />
      ) : (
        <Tabs
          destroyInactiveTabPane
          items={[
            { key: 'report', label: t('opening.tabReport'), children: <ReportTab legalEntityId={choice.legalEntityId} month={choice.monthIso} /> },
            { key: 'comparison', label: t('opening.tabComparison'), children: <ComparisonTab legalEntityId={choice.legalEntityId} /> },
          ]}
        />
      )}
    </div>
  );
}

function ReportTab({ legalEntityId, month }: { legalEntityId: string; month: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useOpeningReport(legalEntityId, month);
  const [signing, setSigning] = useState(false);
  const r = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!r) return <DataTable data={[]} isLoading />;
  const stale = !!r.signoff && r.signoff.totalsSha256 !== r.totalsSha256;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      {r.lockedSince ? <Alert type="info" showIcon message={t('opening.locked', { month: monthLabel(r.lockedSince) })} /> : null}
      {r.totals.length === 0 ? (
        <Alert type="warning" showIcon message={t('opening.nothingLoaded')} />
      ) : !r.signoff ? (
        <Alert type="warning" showIcon message={t('opening.notSigned')} />
      ) : stale ? (
        <Alert type="warning" showIcon message={t('opening.signedStale', { at: formatDateTime(r.signoff.signedAt) })} />
      ) : (
        <Alert
          type="success"
          showIcon
          message={t('opening.signed', { at: formatDateTime(r.signoff.signedAt), count: r.signoff.issueCount })}
          description={r.signoff.note ?? undefined}
        />
      )}
      <Card
        size="small"
        extra={
          <PermissionGate anyOf={P.OPENING_SIGNOFF}>
            <Button type="primary" icon={<SafetyCertificateOutlined />} disabled={r.totals.length === 0} onClick={() => setSigning(true)}>
              {t('opening.signOff')}
            </Button>
          </PermissionGate>
        }
      >
        <DescriptionList
          items={[
            { label: t('field.taxYear'), value: r.taxYear },
            { label: t('field.goLiveMonth'), value: monthLabel(r.goLiveMonth) },
            { label: t('field.issueCount'), value: r.issueCount > 0 ? <Tag color="orange">{r.issueCount}</Tag> : 0 },
            { label: t('field.lockedSince'), value: r.lockedSince ? formatDate(r.lockedSince) : null, hideEmpty: true },
            { label: t('field.totalsHash'), value: <Typography.Text code>{r.totalsSha256.slice(0, 16)}</Typography.Text> },
          ]}
        />
      </Card>
      <Card size="small" title={t('opening.totals')} extra={<Typography.Text type="secondary">{t('opening.totalsHint')}</Typography.Text>}>
        <TotalsTable totals={r.totals} />
      </Card>
      <Card size="small" title={t('opening.employees')}>
        <IssuesTable employees={r.employees} />
      </Card>
      {signing ? <SignOffModal report={r} onClose={() => setSigning(false)} /> : null}
    </Space>
  );
}

function TotalsTable({ totals }: { totals: OpeningTotal[] }) {
  const { t } = useTranslation(GOLIVE_NS);
  const rows = [...totals].sort((a, b) => a.month.localeCompare(b.month) || a.source.localeCompare(b.source) || a.code.localeCompare(b.code));
  const sources = [...new Set(rows.map((x) => x.source))];
  return (
    <DataTable<OpeningTotal>
      rowKey={(x) => `${x.month}|${x.source}|${x.code}`}
      data={rows}
      size="small"
      columns={[
        { title: t('field.month'), dataIndex: 'month', render: (m: string) => monthLabel(m) },
        {
          title: t('field.source'),
          dataIndex: 'source',
          filters: sources.map((s) => ({ text: t(`opening.source.${s}`, { defaultValue: s }), value: s })),
          onFilter: (v, x) => x.source === v,
          render: (s: string) => <Tag>{t(`opening.source.${s}`, { defaultValue: s })}</Tag>,
        },
        { title: t('field.code'), dataIndex: 'code', render: (c: string) => <code>{c}</code> },
        { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (a: number | string) => formatMoney(a) },
      ]}
    />
  );
}

/** `MISSING_MONTH:2026-03-01` / `SI_MISMATCH:2026-03-01:HI` in words. */
export function IssueTag({ issue }: { issue: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [kind, date = '', type = ''] = issue.split(':');
  const label = t(`opening.issue.${kind}`, { month: monthLabel(date), type, defaultValue: issue });
  return <Tag color={kind === 'MISSING_MONTH' ? 'red' : 'orange'}>{label}</Tag>;
}

function IssuesTable({ employees }: { employees: EmployeeIssues[] }) {
  const { t } = useTranslation(GOLIVE_NS);
  return (
    <DataTable<EmployeeIssues>
      rowKey="employmentId"
      data={employees}
      size="small"
      locale={{ emptyText: t('opening.noIssues') }}
      columns={[
        { title: t('field.employeeNo'), dataIndex: 'employeeNo', render: (n?: string | null, e?: EmployeeIssues) => n ?? <EmployeeName id={e?.employmentId} /> },
        { title: t('field.fullName'), dataIndex: 'fullName' },
        {
          title: t('field.issues'),
          dataIndex: 'issues',
          render: (issues: string[]) => (
            <Space size={[4, 4]} wrap>
              {issues.map((i) => (
                <IssueTag key={i} issue={i} />
              ))}
            </Space>
          ),
        },
      ]}
    />
  );
}

function SignOffModal({ report, onClose }: { report: OpeningReport; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ acceptDifferences?: boolean; note?: string }>();
  const sign = useSignOffOpening();
  const open = report.issueCount > 0;
  const submit = async () => {
    let v: { acceptDifferences?: boolean; note?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await sign.mutateAsync({
        legalEntityId: report.legalEntityId,
        goLiveMonth: report.goLiveMonth,
        acceptDifferences: !!v.acceptDifferences,
        note: v.note?.trim() || null,
      });
      fb.done(t('opening.signedDone'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('opening.signOffTitle')} okText={t('opening.signOff')} onOk={() => void submit()} confirmLoading={sign.isPending} onCancel={onClose}>
      <Typography.Paragraph type="secondary">{t('opening.signOffHint')}</Typography.Paragraph>
      {sign.error ? <ProblemAlert error={sign.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        {open ? (
          <Form.Item
            name="acceptDifferences"
            valuePropName="checked"
            rules={[{ validator: (_, v) => (v ? Promise.resolve() : Promise.reject(new Error(t('opening.acceptRequired')))) }]}
          >
            <Checkbox>{t('opening.acceptDifferences', { count: report.issueCount })}</Checkbox>
          </Form.Item>
        ) : null}
        <Form.Item name="note" label={t('field.note')} rules={open ? [{ required: true, whitespace: true, message: t('opening.noteRequired') }] : []}>
          <Input.TextArea rows={3} maxLength={2000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function ComparisonTab({ legalEntityId }: { legalEntityId: string }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useComparisonElements(legalEntityId);
  const v = q.data;
  const unknown = new Set(v?.unknownTargets ?? []);
  // run totals read "TOTAL.NET – Thực lĩnh"; component codes stay as they are (code – name is the catalogue's own)
  const elementLabel = (e: string) =>
    e.startsWith('TOTAL.') ? `${e} – ${t(`comparison.total.${e.slice('TOTAL.'.length)}`, { defaultValue: e })}` : e;
  const rows = Object.entries(v?.mapping ?? {})
    .map(([column, element]) => ({ column, element }))
    .sort((a, b) => a.column.localeCompare(b.column));
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('comparison.hint')}
      </Typography.Paragraph>
      {v && v.unknownTargets.length > 0 ? <Alert type="error" showIcon message={t('comparison.unknown', { codes: v.unknownTargets.join(', ') })} /> : null}
      <DataTable<{ column: string; element: string }>
        rowKey="column"
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('comparison.empty') }}
        columns={[
          { title: t('comparison.column'), dataIndex: 'column', render: (c: string) => <code>{c}</code> },
          {
            title: t('comparison.element'),
            dataIndex: 'element',
            render: (e: string) => (
              <Space>
                <code>{elementLabel(e)}</code>
                {unknown.has(e) ? <Tag color="red">{t('comparison.unknownTag')}</Tag> : null}
              </Space>
            ),
          },
        ]}
      />
      {v ? (
        <Card size="small" title={t('comparison.elements', { count: v.elements.length })}>
          <Space size={[4, 4]} wrap>
            {v.elements.map((e) => (
              <Tag key={e}>{elementLabel(e)}</Tag>
            ))}
          </Space>
        </Card>
      ) : null}
    </Space>
  );
}
