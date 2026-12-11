import { useState } from 'react';
import { Button } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, StatusTag } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import type { MyRequest } from './api';
import { useEmploymentChoice, useMyRequests } from './queries';
import { RequestCorrectionDrawer } from './RequestCorrectionDrawer';
import { EssFrame, MonthPicker, monthRange, thisMonth, useLang } from './shared';
import { ESS_REQUESTS_NS } from './requestsI18n';

/**
 * "My attendance corrections" (BR-ATT-036; BRD review 2026-12-07 Q5, R2-06): the employee's correction requests of a
 * month with their approval status, and a new request for any past day.
 */
export function MyCorrectionsPage() {
  const { t } = useTranslation(ESS_REQUESTS_NS);
  const lang = useLang();
  const choice = useEmploymentChoice();
  const canRequest = usePermission(P.TIMESHEET_CORRECTION_REQUEST);
  const [month, setMonth] = useState(thisMonth);
  const [open, setOpen] = useState(false);
  const q = useMyRequests({ employmentId: choice.employmentId, lang, ...monthRange(month) }, choice.ready);
  const rows = (q.data ?? []).filter((r) => r.kind === 'CORRECTION');

  return (
    <EssFrame
      title={t('corrections.title')}
      subTitle={t('corrections.intro')}
      extra={
        canRequest ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('corrections.new')}
          </Button>
        ) : null
      }
      controls={<MonthPicker value={month} onChange={setMonth} />}
    >
      <DataTable<MyRequest>
        size="small"
        rowKey="id"
        data={rows}
        isLoading={q.isFetching}
        error={q.error}
        columns={[
          { title: t('corrections.date'), dataIndex: 'fromDate', render: (v: string) => formatDate(v) },
          {
            title: t('corrections.type'),
            key: 'type',
            render: (_, r) => (r.subject ? t(`correction.types.${r.subject}`, { defaultValue: r.subject }) : '—'),
          },
          {
            title: t('corrections.subject'),
            key: 'subject',
            render: (_, r) => (r.subjectLabel && r.subjectLabel !== r.subject ? r.subjectLabel : ''),
          },
          {
            title: t('corrections.status'),
            key: 'status',
            render: (_, r) => <StatusTag status={r.status} labels={{ [r.status]: r.statusLabel }} />,
          },
          { title: t('corrections.decidedAt'), dataIndex: 'decidedAt', render: formatDateTime },
        ]}
      />
      <RequestCorrectionDrawer open={open} onClose={() => setOpen(false)} employmentId={choice.employmentId} />
    </EssFrame>
  );
}
