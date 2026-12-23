import { useState } from 'react';
import { DatePicker, Space } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate } from '@/shared/format';
import { OrgUnitSelect } from '../../common';
import type { ShiftSwap } from './api';
import { useShiftSwaps } from './queries';
import { ROSTER_NS } from './i18n';

/** Shift swap requests of the rosters in scope (BR-ATT-019), for shift leads and T&A admins; decisions are Core tasks. */
export function ShiftSwapsPage() {
  const { t } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const [orgUnitId, setOrgUnitId] = useState<UUID | undefined>();
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().subtract(7, 'day'), dayjs().add(60, 'day')]);
  const q = useShiftSwaps({ orgUnitId, from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE) });
  return (
    <div>
      <PageHeader title={t('swaps.title')} subTitle={t('swaps.subtitle')}>
        <Space wrap>
          <OrgUnitSelect aria-label={tc('field.orgUnit')} placeholder={t('rosters.allUnits')} style={{ width: 320 }} value={orgUnitId} onChange={setOrgUnitId} />
          <DatePicker.RangePicker
            aria-label={t('rosters.range')}
            format={DATE_FORMAT}
            allowClear={false}
            value={range}
            onChange={(v) => {
              if (v?.[0] && v[1]) setRange([v[0], v[1]]);
            }}
          />
        </Space>
      </PageHeader>
      <SwapTable rows={q.data} loading={q.isLoading} error={q.error} />
    </div>
  );
}

/** The swap requests table shared by the shift lead's list and "my shift swaps". */
export function SwapTable({
  rows,
  loading,
  error,
  actions,
}: {
  rows?: ShiftSwap[];
  loading: boolean;
  error: unknown;
  actions?: (s: ShiftSwap) => React.ReactNode;
}) {
  const { t } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const statusLabels = t('swapStatus', { returnObjects: true }) as Record<string, string>;
  return (
    <DataTable<ShiftSwap>
      rowKey="id"
      data={rows}
      isLoading={loading}
      error={error}
      locale={{ emptyText: t('swaps.empty') }}
      columns={[
        { title: t('swaps.requester'), key: 'requester', render: (_, s) => s.requesterLabel ?? s.requesterEmploymentId.slice(-8) },
        { title: t('swaps.requesterDate'), dataIndex: 'requesterDate', render: (d: string) => formatDate(d) },
        { title: t('swaps.partner'), key: 'partner', render: (_, s) => s.partnerLabel ?? s.partnerEmploymentId.slice(-8) },
        { title: t('swaps.partnerDate'), dataIndex: 'partnerDate', render: (d: string) => formatDate(d) },
        { title: tc('field.reason'), dataIndex: 'reasonText' },
        {
          title: t('field.status'),
          key: 'status',
          render: (_, s) => (
            <>
              <StatusTag status={s.status} labels={statusLabels} />
              {s.failureReason ? <div>{s.failureReason}</div> : null}
            </>
          ),
        },
        ...(actions ? [{ title: tc('field.actions'), key: 'actions', render: (_: unknown, s: ShiftSwap) => actions(s) }] : []),
      ]}
    />
  );
}
