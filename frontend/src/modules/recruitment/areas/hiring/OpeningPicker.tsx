import { useQuery } from '@tanstack/react-query';
import { Input, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { openingsApi } from '../planning/api';
import { NS } from './components';

interface PickerOption {
  value: UUID;
  label: string;
}

interface InternalJob {
  id: UUID;
  code: string;
  titleVi: string;
}

/**
 * The open job openings to pick from: `all` lists the openings HR may see (planning area), `internal` the internal
 * job board an employee sees (ESS). Without access to the list the field falls back to typing the opening id.
 */
export function OpeningPicker({
  id,
  source,
  value,
  onChange,
}: {
  id?: string;
  source: 'all' | 'internal';
  value?: UUID;
  onChange?: (v: UUID) => void;
}) {
  const { t } = useTranslation(NS);
  const options = useQuery({
    queryKey: ['rec', 'opening-picker', source],
    queryFn: async (): Promise<PickerOption[]> =>
      source === 'all'
        ? (await openingsApi.list({ status: 'OPEN' })).map((o) => ({ value: o.id, label: `${o.code} · ${o.titleVi}` }))
        : (await http.get<InternalJob[]>('/recruitment/internal-board/jobs')).map((j) => ({
            value: j.id,
            label: `${j.code} · ${j.titleVi}`,
          })),
    retry: false,
  });
  if (options.isError) {
    return <Input id={id} value={value} onChange={(e) => onChange?.(e.target.value)} />;
  }
  return (
    <Select
      id={id}
      showSearch
      optionFilterProp="label"
      loading={options.isLoading}
      options={options.data ?? []}
      value={value}
      onChange={onChange}
      placeholder={t('my.openingPlaceholder')}
    />
  );
}
