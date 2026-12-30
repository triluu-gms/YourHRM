import { useState } from 'react';
import { Button, DatePicker, Select, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { toIsoDate } from '../../common';
import { COMPLIANCE_STATUSES, type ComplianceRow } from './api';
import { useCompliance, useExportCompliance } from './queries';
import { TRAINING_NS } from './i18n';

const COLOR: Record<string, string> = { COMPLIANT: 'green', EXPIRING: 'gold', EXPIRED: 'red', GRACE: 'blue', MISSING: 'red' };

/** Mandatory training compliance report (BR-PPL-102) with the CSV export. */
export function TrainingCompliancePage() {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [asOf, setAsOf] = useState<Dayjs | null>(null);
  const [status, setStatus] = useState<string | undefined>();
  const iso = toIsoDate(asOf) ?? undefined;
  const query = useCompliance(iso, status);
  const exporter = useExportCompliance();

  const doExport = async () => {
    try {
      await exporter.mutateAsync({ asOf: iso, status });
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={tt('compliance.title')}
        subTitle={tt('compliance.intro')}
        extra={
          <>
            <DatePicker format={DATE_FORMAT} placeholder={tt('compliance.asOf')} value={asOf} onChange={setAsOf} />
            <Select
              allowClear
              style={{ width: 200 }}
              placeholder={tt('compliance.status')}
              value={status}
              onChange={setStatus}
              options={COMPLIANCE_STATUSES.map((s) => ({ value: s, label: tt(`complianceStatuses.${s}`) }))}
            />
            <Button onClick={() => void doExport()} loading={exporter.isPending}>
              {tt('compliance.export')}
            </Button>
          </>
        }
      />
      <DataTable<ComplianceRow>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        rowKey={(r) => `${r.employmentId}-${r.requirementCode}`}
        locale={{ emptyText: tt('compliance.empty') }}
        columns={[
          { title: tt('compliance.employee'), key: 'employee', render: (_, r) => `${r.employeeNo} – ${r.employeeName}` },
          { title: tt('compliance.requirement'), key: 'req', render: (_, r) => `${r.requirementCode} – ${r.requirementName}` },
          { title: tt('compliance.lastCompleted'), dataIndex: 'lastCompleted', render: (v: string | null) => formatDate(v) || '—' },
          { title: tt('compliance.validUntil'), dataIndex: 'validUntil', render: (v: string | null) => formatDate(v) || '—' },
          {
            title: tt('compliance.status'),
            dataIndex: 'status',
            render: (v: string) => <Tag color={COLOR[v]}>{tt(`complianceStatuses.${v}`)}</Tag>,
          },
        ]}
      />
    </div>
  );
}
