import { useState } from 'react';
import { DatePicker, Space } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { ISO_DATE } from '@/shared/format';
import { useLegalEntities } from './lookups';
import { LegalEntitySelect } from './Pickers';
import { PAY_NS } from './i18n';

/**
 * The legal entity and month (or tax year) a statutory screen works on (SI declarations, PIT reports, finalisation).
 * Defaults are derived, not stored: the first legal entity, the current month / year.
 */
export function useStatutoryChoice(defaults: { month?: Dayjs; year?: number } = {}) {
  const les = useLegalEntities();
  const [picked, setPicked] = useState<{ legalEntityId?: UUID; month?: Dayjs; year?: number }>({});
  const legalEntityId = picked.legalEntityId ?? les.data?.[0]?.id;
  const month = (picked.month ?? defaults.month ?? dayjs()).startOf('month');
  const year = picked.year ?? defaults.year ?? dayjs().year();
  return {
    legalEntityId,
    month,
    monthIso: month.format(ISO_DATE) as ISODate,
    year,
    setLegalEntityId: (id: UUID | undefined) => setPicked((p) => ({ ...p, legalEntityId: id })),
    setMonth: (m: Dayjs) => setPicked((p) => ({ ...p, month: m })),
    setYear: (y: number) => setPicked((p) => ({ ...p, year: y })),
  };
}

export type StatutoryChoice = ReturnType<typeof useStatutoryChoice>;

/** The pickers of {@link useStatutoryChoice}: legal entity plus a month or a year picker. */
export function StatutoryBar({ choice, mode }: { choice: StatutoryChoice; mode: 'month' | 'year' }) {
  const { t } = useTranslation(PAY_NS);
  return (
    <Space wrap>
      <LegalEntitySelect
        aria-label={t('statutory.legalEntity')}
        placeholder={t('statutory.legalEntity')}
        allowClear={false}
        style={{ width: 280 }}
        value={choice.legalEntityId}
        onChange={choice.setLegalEntityId}
      />
      {mode === 'month' ? (
        <DatePicker
          picker="month"
          format="MM/YYYY"
          aria-label={t('statutory.month')}
          allowClear={false}
          value={choice.month}
          onChange={(d) => d && choice.setMonth(d)}
        />
      ) : (
        <DatePicker
          picker="year"
          aria-label={t('statutory.year')}
          allowClear={false}
          value={dayjs().year(choice.year)}
          onChange={(d) => d && choice.setYear(d.year())}
        />
      )}
    </Space>
  );
}
