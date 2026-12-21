import { Select, Tag, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { StatusTag } from '@/shared/components';
import type { Classification } from './api';
import { useLegalEntities, useOrgUnits } from './queries';
import { PLANNING_NS } from './i18n';

/** Status tag with this area's labels (plans, requisitions, openings, postings). */
export function RecStatus({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(PLANNING_NS);
  return <StatusTag status={status} labels={status ? { [status]: t(`status.${status}`, { defaultValue: status }) } : undefined} />;
}

const CLASS_COLOURS: Record<Classification, string> = { WITHIN_PLAN: 'green', OVER_PLAN: 'orange', UNPLANNED: 'red' };

export function ClassificationTag({ value }: { value: Classification }) {
  const { t } = useTranslation(PLANNING_NS);
  return <Tag color={CLASS_COLOURS[value]}>{t(`classification.${value}`)}</Tag>;
}

export function LegalEntitySelect(props: SelectProps<UUID>) {
  const query = useLegalEntities();
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={query.isLoading}
      options={(query.data ?? []).map((le) => ({
        value: le.id,
        label: `${le.code} – ${le.current?.shortName ?? le.current?.legalNameVi ?? ''}`,
      }))}
      {...props}
    />
  );
}

export function OrgUnitSelect({ legalEntityId, ...props }: SelectProps<UUID> & { legalEntityId?: UUID }) {
  const query = useOrgUnits();
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={query.isLoading}
      options={(query.data ?? [])
        .filter((u) => !legalEntityId || !u.legalEntityId || u.legalEntityId === legalEntityId)
        .map((u) => ({ value: u.id, label: `${u.code} – ${u.nameVi ?? u.nameEn ?? ''}` }))}
      {...props}
    />
  );
}

/** Org unit label from the Core lookup (falls back to the id prefix). */
export function useOrgUnitName() {
  const query = useOrgUnits();
  return (id?: UUID | null, fallback?: string | null) => {
    if (!id) return '—';
    const u = query.data?.find((x) => x.id === id);
    return u ? `${u.code} – ${u.nameVi ?? u.nameEn ?? ''}` : (fallback ?? id.slice(0, 8));
  };
}
