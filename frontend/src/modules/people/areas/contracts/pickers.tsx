import { Select, type SelectProps } from 'antd';
import { useQueries } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import type { UUID } from '@/shared/api';
import { formatDate } from '@/shared/format';
import { appendicesApi, type AppendixView, type ExpiringContract } from './api';
import { CONTRACTS_NS } from './i18n';
import { contractKeys, useContracts, useExpiringContracts } from './queries';

/**
 * Pickers for contract records used by other areas (BR-PPL-040/054/055), so forms never ask for a raw id:
 * searchable by contract / appendix number and employee number, showing labels.
 */
type Base = Omit<SelectProps<UUID>, 'options' | 'loading'>;

const common = { showSearch: true, optionFilterProp: 'label', allowClear: true } as const;

/** The label of an appendix option: number, contract number, effective date and status. */
export function appendixLabel(a: AppendixView, statusLabel: (s: string) => string): string {
  return [a.appendixNo ?? '—', a.contractNo, formatDate(a.effectiveDate), statusLabel(a.status)]
    .filter(Boolean)
    .join(' · ');
}

/** Appendices (not cancelled) of every contract of one employment, newest first. */
export function AppendixSelect({ employmentId, ...props }: Base & { employmentId: UUID }) {
  const { t } = useTranslation(CONTRACTS_NS);
  const contracts = useContracts(employmentId);
  const ids = (contracts.data ?? []).filter((c) => c.status !== 'CANCELLED').map((c) => c.id);
  const appendices = useQueries({
    queries: ids.map((id) => ({ queryKey: contractKeys.appendices(id), queryFn: () => appendicesApi.list(id) })),
  });
  const options = appendices
    .flatMap((q) => q.data ?? [])
    .filter((a) => a.status !== 'CANCELLED')
    .sort((a, b) => b.effectiveDate.localeCompare(a.effectiveDate))
    .map((a) => ({ value: a.id, label: appendixLabel(a, (s) => t(`status.${s}`, { defaultValue: s })) }));
  return (
    <Select<UUID>
      {...common}
      loading={contracts.isLoading || appendices.some((q) => q.isLoading)}
      notFoundContent={t('pickers.noAppendices')}
      placeholder={t('pickers.appendixPlaceholder')}
      options={options}
      {...props}
    />
  );
}

/** The label of an expiring-contract option: employee number, contract number, end date and days left. */
export function expiringContractLabel(c: ExpiringContract, t: TFunction): string {
  return [
    c.employeeNo,
    c.contractNo,
    t('pickers.endsOn', { date: formatDate(c.endDate) }),
    c.daysLeft < 0 ? t('pickers.expiredDaysAgo', { days: -c.daysLeft }) : t('pickers.daysLeft', { days: c.daysLeft }),
  ]
    .filter(Boolean)
    .join(' · ');
}

/**
 * Fixed-term contracts in scope ending within a year (or already expired without a following contract) that were
 * not renewed: the candidates for a separation at contract expiry (BR-PPL-054).
 */
export function ExpiringContractSelect({ legalEntityId, ...props }: Base & { legalEntityId?: UUID }) {
  const { t } = useTranslation(CONTRACTS_NS);
  const q = useExpiringContracts({ withinDays: 366, legalEntityId });
  const options = (q.data ?? [])
    .filter((c) => !c.followingContractId)
    .map((c) => ({ value: c.contractId, label: expiringContractLabel(c, t) }));
  return (
    <Select<UUID>
      {...common}
      loading={q.isLoading}
      notFoundContent={t('pickers.noExpiring')}
      placeholder={t('pickers.expiringPlaceholder')}
      options={options}
      {...props}
    />
  );
}
