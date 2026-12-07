import { useState } from 'react';
import { Button, Card, Col, Empty, Row, Statistic, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate, today } from '@/shared/format';
import { EmployeeSelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { SiMonth } from './api';
import { useSiHistory, useSiYears } from './queries';
import { money, monthLabel, pct, SiStatusTag } from './components';
import { AdjustModal } from './forms';
import { INSURANCE_NS } from './i18n';

/** The SI contribution history of an employment, its years of contribution and manual adjustments (US-PAY-064). */
export function SiHistoryPage() {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INSURANCE_NS);
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [adjusting, setAdjusting] = useState<SiMonth | null>(null);
  const asOf = today();
  const history = useSiHistory(employmentId);
  const years = useSiYears(employmentId, asOf);
  const rows = [...(history.data ?? [])].sort(
    (a, b) => b.contributionMonth.localeCompare(a.contributionMonth) || a.insuranceType.localeCompare(b.insuranceType),
  );

  return (
    <div>
      <PageHeader title={ti('history.title')} subTitle={ti('history.subTitle')}>
        <EmployeeSelect aria-label={ti('field.employee')} style={{ width: 360 }} value={employmentId} onChange={setEmploymentId} />
      </PageHeader>
      {!employmentId ? (
        <Empty description={ti('history.pickEmployee')} />
      ) : (
        <>
          <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
            <Col xs={24} md={8}>
              <Card size="small">
                <Statistic title={ti('history.siMonths')} value={years.data?.siMonths ?? '–'} />
              </Card>
            </Col>
            <Col xs={24} md={8}>
              <Card size="small">
                <Statistic title={ti('history.siYears')} value={years.data?.siYears ?? '–'} />
              </Card>
            </Col>
            <Col xs={24} md={8}>
              <Card size="small">
                <Statistic title={ti('history.uiMonths')} value={years.data?.uiMonths ?? '–'} />
              </Card>
            </Col>
          </Row>
          <DataTable<SiMonth>
            rowKey="id"
            data={rows}
            isLoading={history.isLoading}
            error={history.error}
            locale={{ emptyText: ti('history.empty') }}
            title={() => ti('history.asOf', { date: formatDate(asOf) })}
            columns={[
              { title: ti('field.month'), dataIndex: 'contributionMonth', render: monthLabel },
              { title: ti('field.type'), dataIndex: 'insuranceType', render: (s: string) => ti(`siType.${s}`, { defaultValue: s }) },
              { title: ti('field.unit'), dataIndex: 'siUnitCode', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
              { title: ti('field.source'), dataIndex: 'source', render: (s: string) => <Tag>{ti(`source.${s}`, { defaultValue: s })}</Tag> },
              {
                title: t('field.status'),
                key: 'status',
                render: (_, r) => (
                  <>
                    <SiStatusTag status={r.status} />
                    {r.exemptionReasonCode ? <code>{r.exemptionReasonCode}</code> : null}
                  </>
                ),
              },
              { title: ti('field.basis'), dataIndex: 'basisAmount', align: 'right', render: money },
              { title: ti('field.eeRate'), dataIndex: 'eeRate', align: 'right', render: pct },
              { title: ti('field.employee'), dataIndex: 'eeAmount', align: 'right', render: money },
              { title: ti('field.erRate'), dataIndex: 'erRate', align: 'right', render: pct },
              { title: ti('field.employer'), dataIndex: 'erAmount', align: 'right', render: money },
              {
                title: '',
                key: 'actions',
                render: (_, r) => (
                  <PermissionGate anyOf={P.SI_UPDATE}>
                    <Button size="small" onClick={() => setAdjusting(r)}>
                      {ti('adjust.button')}
                    </Button>
                  </PermissionGate>
                ),
              },
            ]}
          />
        </>
      )}
      {adjusting ? <AdjustModal row={adjusting} onClose={() => setAdjusting(null)} /> : null}
    </div>
  );
}
