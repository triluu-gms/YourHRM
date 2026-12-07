import { Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { BOOLEAN_FLAGS, type ComponentFlags, type ComponentType } from './api';
import { COMPONENTS_NS } from './i18n';

const TYPE_COLOURS: Record<ComponentType, string> = {
  EARNING: 'green',
  ALLOWANCE: 'cyan',
  DEDUCTION: 'volcano',
  EMPLOYER_CONTRIBUTION: 'purple',
  INFORMATION: 'default',
};

export function TypeTag({ type }: { type: ComponentType }) {
  const { t } = useTranslation(COMPONENTS_NS);
  return <Tag color={TYPE_COLOURS[type] ?? 'default'}>{t(`type.${type}`, { defaultValue: type })}</Tag>;
}

const PIT_COLOURS: Record<string, string> = { TAXABLE: 'red', EXEMPT: 'green', PARTIAL_EXEMPT: 'gold' };

/** The BR-PAY-002 flags of a version as compact tags: PIT treatment (with its cap), then every flag that is on. */
export function FlagsSummary({ flags }: { flags: ComponentFlags }) {
  const { t } = useTranslation(COMPONENTS_NS);
  const cap =
    flags.pitTreatment === 'PARTIAL_EXEMPT'
      ? flags.pitCapParamKey ?? (flags.pitCapAmount != null ? formatMoney(flags.pitCapAmount) : null)
      : null;
  return (
    <Space size={[0, 4]} wrap>
      <Tag color={PIT_COLOURS[flags.pitTreatment] ?? 'default'}>
        {t(`pitTreatment.${flags.pitTreatment}`)}
        {cap ? ` (${cap}${flags.pitCapPeriod ? ` / ${t(`capPeriod.${flags.pitCapPeriod}`)}` : ''})` : ''}
      </Tag>
      {flags.prorated ? <Tag>{t('flagShort.prorated')}</Tag> : null}
      {BOOLEAN_FLAGS.filter((f) => flags[f]).map((f) => (
        <Tag key={f} color="blue">
          {t(`flagShort.${f}`)}
        </Tag>
      ))}
      {flags.grossNetScope !== 'BOTH' ? <Tag>{t(`grossNetScope.${flags.grossNetScope}`)}</Tag> : null}
    </Space>
  );
}
