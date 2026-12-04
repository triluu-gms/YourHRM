import { useState } from 'react';
import { Space } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { today } from '@/shared/format';
import { usePayGroupsLookup, usePayPeriods, type PayPeriodLookup } from './lookups';
import { PayGroupPicker, PayPeriodSelect } from './Pickers';
import { PAY_NS } from './i18n';

export interface PeriodChoice {
  payGroupId?: UUID;
  periodId?: UUID;
  period?: PayPeriodLookup;
  /** The pay group's periods are loaded (and may be none). */
  loaded?: boolean;
}

/**
 * Pay group + pay period chooser. Starts on the first pay group and the period that contains today (else the latest),
 * and moves to that period again when the pay group changes.
 */
export function usePeriodChoice(): [PeriodChoice, (c: { payGroupId?: UUID; periodId?: UUID }) => void] {
  const groups = usePayGroupsLookup();
  const [picked, setPicked] = useState<{ payGroupId?: UUID; periodId?: UUID }>({});
  const payGroupId = picked.payGroupId ?? (groups.data?.find((g) => g.status === 'ACTIVE') ?? groups.data?.[0])?.id;
  const periods = usePayPeriods(payGroupId);
  const list = periods.data ?? [];
  const d = today();
  const fallback = list.find((p) => p.periodStart <= d && d <= p.periodEnd) ?? list[list.length - 1];
  const period = list.find((p) => p.id === picked.periodId) ?? fallback;

  return [
    { payGroupId, periodId: period?.id, period, loaded: periods.isSuccess },
    (c) => setPicked(c.payGroupId !== payGroupId ? { payGroupId: c.payGroupId } : { payGroupId, periodId: c.periodId }),
  ];
}

export function PeriodBar({ value, onChange }: { value: PeriodChoice; onChange: (c: { payGroupId?: UUID; periodId?: UUID }) => void }) {
  const { t } = useTranslation(PAY_NS);
  return (
    <Space wrap>
      <PayGroupPicker
        aria-label={t('period.payGroup')}
        placeholder={t('period.payGroup')}
        style={{ width: 260 }}
        allowClear={false}
        value={value.payGroupId}
        onChange={(payGroupId) => onChange({ payGroupId, periodId: undefined })}
      />
      <PayPeriodSelect
        aria-label={t('period.period')}
        placeholder={t('period.period')}
        style={{ width: 280 }}
        allowClear={false}
        payGroupId={value.payGroupId}
        value={value.periodId}
        onChange={(periodId) => onChange({ payGroupId: value.payGroupId, periodId })}
      />
    </Space>
  );
}
