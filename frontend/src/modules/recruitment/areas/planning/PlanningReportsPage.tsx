import { useState } from 'react';
import { Alert, Card, Checkbox, Col, DatePicker, Row, Space, Statistic, Tabs } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import type { AgeingRow } from './api';
import { ClassificationTag, LegalEntitySelect, RecStatus, useOrgUnitName } from './components';
import { ActualsTable } from './PlanDetailPage';
import { useAgeingReport, usePlanVsActual } from './queries';
import { PLANNING_NS } from './i18n';

/** Planning reports: R-02 requisition status and ageing, R-01 headcount plan vs actual. */
export function PlanningReportsPage() {
  const { t } = useTranslation(PLANNING_NS);
  return (
    <div>
      <PageHeader title={t('report.title')} />
      <Tabs
        items={[
          { key: 'ageing', label: t('report.ageing'), children: <Ageing /> },
          { key: 'plan', label: t('report.planVsActual'), children: <PlanVsActual /> },
        ]}
      />
    </div>
  );
}

function Ageing() {
  const { t } = useTranslation(PLANNING_NS);
  const unitName = useOrgUnitName();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [includeClosed, setIncludeClosed] = useState(false);
  const query = useAgeingReport({ legalEntityId, includeClosed });
  const report = query.data;
  return (
    <div>
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect allowClear aria-label={t('common.legalEntity')} placeholder={t('common.pickLegalEntity')} style={{ width: 320 }} value={legalEntityId} onChange={setLegalEntityId} />
        <Checkbox checked={includeClosed} onChange={(e) => setIncludeClosed(e.target.checked)}>
          {t('report.includeClosed')}
        </Checkbox>
      </Space>
      {report ? (
        <Row gutter={12} style={{ marginBottom: 12 }}>
          <Col>
            <Card size="small">
              <Statistic title={t('common.openVacancies')} value={report.openVacancies} />
            </Card>
          </Col>
          <Col>
            <Card size="small">
              <Statistic title={t('report.averageCycle')} value={report.averageApprovalCycleDays ?? '—'} />
            </Card>
          </Col>
          {Object.entries(report.byAgeing).map(([bucket, n]) => (
            <Col key={bucket}>
              <Card size="small">
                <Statistic title={`${t('report.bucket')} ${bucket}`} value={n} />
              </Card>
            </Col>
          ))}
        </Row>
      ) : null}
      <DataTable<AgeingRow>
        data={report?.rows}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('common.code'), dataIndex: 'code' },
          { title: t('common.orgUnit'), key: 'unit', render: (_, r) => r.orgUnitName ?? unitName(r.orgUnitId) },
          { title: t('requisition.classification'), dataIndex: 'classification', render: (c: AgeingRow['classification']) => <ClassificationTag value={c} /> },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <RecStatus status={s} /> },
          { title: t('common.vacancies'), dataIndex: 'vacancies', align: 'right' },
          { title: t('common.openVacancies'), dataIndex: 'openVacancies', align: 'right' },
          { title: t('common.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDate(d) },
          { title: t('report.daysOpen'), dataIndex: 'daysOpen', align: 'right' },
          { title: t('report.approvalCycle'), dataIndex: 'approvalCycleDays', align: 'right', render: (v?: number | null) => v ?? '—' },
        ]}
      />
    </div>
  );
}

function PlanVsActual() {
  const { t } = useTranslation(PLANNING_NS);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [date, setDate] = useState<Dayjs>(dayjs());
  const query = usePlanVsActual({ legalEntityId, date: date.format(ISO_DATE) });
  return (
    <div>
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect aria-label={t('common.legalEntity')} placeholder={t('common.pickLegalEntity')} style={{ width: 320 }} value={legalEntityId} onChange={setLegalEntityId} />
        <DatePicker aria-label={t('report.asOf')} format={DATE_FORMAT} allowClear={false} value={date} onChange={(d) => d && setDate(d)} />
      </Space>
      {query.error ? (
        isProblem(query.error, 'not-found') ? (
          <Alert type="info" showIcon message={t('report.noPlan')} />
        ) : (
          <ProblemAlert error={query.error} />
        )
      ) : query.data ? (
        <ActualsTable actual={query.data} />
      ) : null}
    </div>
  );
}
