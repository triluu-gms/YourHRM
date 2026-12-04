import { useState } from 'react';
import { Button, Card, Col, DatePicker, Empty, Row, Space, Statistic, Table, Tabs, Tag } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { EmployeeSelect, StatutoryBar, useStatutoryChoice } from '../../common';
import { pitApi, type ReportRow, type TaxCodeProblem, type YtdMonth } from './api';
import { useMonthlyReport, useTaxCodeCheck, usePitMutation, useYtd } from './queries';
import { money, monthLabel, ResidencyTag } from './components';
import { PIT_NS } from './i18n';

/** Monthly PIT report with its Excel export, a year-to-date statement per employee and the tax-code check (EP-PAY-07). */
export function PitReportsPage() {
  const { t: tt } = useTranslation(PIT_NS);
  const choice = useStatutoryChoice();
  const [tab, setTab] = useState('monthly');
  return (
    <div>
      <PageHeader title={tt('reports.title')} subTitle={tt('reports.subTitle')}>
        {tab !== 'ytd' ? <StatutoryBar choice={choice} mode="month" /> : null}
      </PageHeader>
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: 'monthly', label: tt('reports.monthly'), children: <MonthlyTab legalEntityId={choice.legalEntityId} month={choice.monthIso} /> },
          { key: 'ytd', label: tt('reports.ytd'), children: <YtdTab /> },
          { key: 'taxCode', label: tt('reports.taxCode'), children: <TaxCodeTab legalEntityId={choice.legalEntityId} month={choice.monthIso} active={tab === 'taxCode'} /> },
        ]}
      />
    </div>
  );
}

function MonthlyTab({ legalEntityId, month }: { legalEntityId?: UUID; month: string }) {
  const { t: tt } = useTranslation(PIT_NS);
  const q = useMonthlyReport(legalEntityId, month);
  const xlsx = usePitMutation(() => pitApi.monthlyXlsx(legalEntityId as UUID, month));
  const r = q.data;
  return (
    <>
      <Row gutter={[12, 12]} style={{ marginBottom: 12 }}>
        <Col xs={24} md={6}>
          <Card size="small">
            <Statistic title={tt('field.headcount')} value={r?.headcount ?? '–'} />
          </Card>
        </Col>
        <Col xs={24} md={6}>
          <Card size="small">
            <Statistic title={tt('field.taxable')} value={r?.taxable ?? '–'} formatter={(v) => (typeof v === 'number' ? formatMoney(v) : String(v))} />
          </Card>
        </Col>
        <Col xs={24} md={6}>
          <Card size="small">
            <Statistic title={tt('field.pit')} value={r?.pit ?? '–'} formatter={(v) => (typeof v === 'number' ? formatMoney(v) : String(v))} />
          </Card>
        </Col>
        <Col xs={24} md={6} style={{ display: 'flex', alignItems: 'center' }}>
          <Button icon={<DownloadOutlined />} disabled={!legalEntityId} loading={xlsx.isPending} onClick={() => xlsx.mutate(undefined)}>
            {tt('reports.xlsx')}
          </Button>
        </Col>
      </Row>
      {xlsx.error ? <ProblemAlert error={xlsx.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<ReportRow>
        rowKey="employmentId"
        data={r?.rows ?? []}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: tt('reports.empty') }}
        scroll={{ x: 1400 }}
        columns={[
          { title: tt('field.employeeNo'), dataIndex: 'employeeNo', fixed: 'left' },
          { title: tt('field.fullName'), dataIndex: 'fullName' },
          { title: tt('field.residency'), dataIndex: 'residency', render: (x: string) => <ResidencyTag residency={x} /> },
          { title: tt('field.method'), dataIndex: 'method', render: (x: string) => tt(`method.${x}`, { defaultValue: x }) },
          { title: tt('field.dependants'), dataIndex: 'dependants', align: 'right' },
          { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
          { title: tt('field.exempt'), dataIndex: 'exempt', align: 'right', render: money },
          { title: tt('field.insurance'), dataIndex: 'insurance', align: 'right', render: money },
          { title: tt('field.familyDeduction'), dataIndex: 'familyDeduction', align: 'right', render: money },
          { title: tt('field.otherDeductions'), dataIndex: 'otherDeductions', align: 'right', render: money },
          { title: tt('field.assessable'), dataIndex: 'assessable', align: 'right', render: money },
          { title: tt('field.pit'), dataIndex: 'pit', align: 'right', render: money },
          { title: tt('field.borneByEmployer'), dataIndex: 'borneByEmployer', align: 'right', render: money },
        ]}
      />
    </>
  );
}

function YtdTab() {
  const { t: tt } = useTranslation(PIT_NS);
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [year, setYear] = useState(dayjs().year());
  const q = useYtd(employmentId, year);
  const s = q.data;
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <EmployeeSelect aria-label={tt('field.employee')} style={{ width: 340 }} value={employmentId} onChange={setEmploymentId} />
        <DatePicker picker="year" aria-label={tt('field.taxYear')} allowClear={false} value={dayjs().year(year)} onChange={(d) => d && setYear(d.year())} />
      </Space>
      {!employmentId ? (
        <Empty description={tt('reports.pickEmployee')} />
      ) : (
        <DataTable<YtdMonth>
          rowKey="taxMonth"
          data={s?.months ?? []}
          isLoading={q.isLoading}
          error={q.error}
          pagination={false}
          locale={{ emptyText: tt('reports.empty') }}
          columns={[
            { title: tt('field.month'), dataIndex: 'taxMonth', render: monthLabel },
            { title: tt('field.source'), dataIndex: 'source', render: (x: string) => <Tag>{tt(`source.${x}`, { defaultValue: x })}</Tag> },
            { title: tt('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
            { title: tt('field.insurance'), dataIndex: 'insurance', align: 'right', render: money },
            { title: tt('field.familyDeduction'), dataIndex: 'familyDeduction', align: 'right', render: money },
            { title: tt('field.otherDeductions'), dataIndex: 'otherDeductions', align: 'right', render: money },
            { title: tt('field.assessable'), dataIndex: 'assessable', align: 'right', render: money },
            { title: tt('field.pit'), dataIndex: 'pit', align: 'right', render: money },
          ]}
          summary={() =>
            s ? (
              <Table.Summary.Row>
                <Table.Summary.Cell index={0} colSpan={2}>
                  <strong>{tt('reports.total')}</strong>
                </Table.Summary.Cell>
                <Table.Summary.Cell index={2} align="right">
                  <strong>{money(s.taxable)}</strong>
                </Table.Summary.Cell>
                <Table.Summary.Cell index={3} align="right">
                  <strong>{money(s.insurance)}</strong>
                </Table.Summary.Cell>
                <Table.Summary.Cell index={4} align="right">
                  <strong>{money(s.familyDeduction)}</strong>
                </Table.Summary.Cell>
                <Table.Summary.Cell index={5} colSpan={2} />
                <Table.Summary.Cell index={7} align="right">
                  <strong>{money(s.pit)}</strong>
                </Table.Summary.Cell>
              </Table.Summary.Row>
            ) : null
          }
        />
      )}
    </>
  );
}

function TaxCodeTab({ legalEntityId, month, active }: { legalEntityId?: UUID; month: string; active: boolean }) {
  const { t: tt } = useTranslation(PIT_NS);
  const q = useTaxCodeCheck(legalEntityId, month, active);
  return (
    <DataTable<TaxCodeProblem>
      rowKey="employmentId"
      data={q.data?.problems ?? []}
      isLoading={q.isLoading}
      error={q.error}
      title={() => (q.data ? tt('reports.taxCodeChecked', { checked: q.data.checked, problems: q.data.problems.length }) : null)}
      locale={{ emptyText: tt('reports.taxCodeOk') }}
      columns={[
        { title: tt('field.employeeNo'), dataIndex: 'employeeNo' },
        { title: tt('field.fullName'), dataIndex: 'fullName' },
        { title: tt('field.problem'), dataIndex: 'code', render: (c: string) => tt(`taxCodeProblem.${c}`, { defaultValue: c }) },
        { title: tt('field.taxCode'), dataIndex: 'taxCodeLast4', render: (x?: string | null) => (x ? `…${x}` : null) },
      ]}
    />
  );
}
