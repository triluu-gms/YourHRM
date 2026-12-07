import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '../api';

/**
 * Employment id → "NV00020 – Họ tên", for any screen that only has the id. Screens never show a UUID (whole or cut):
 * the label comes from the row when it carries one, else from People's directory (`GET /people/employees?ids=`),
 * looked up in batches of up to 200 ids collected over one tick. Outside the caller's scope the lookup finds nothing
 * and a neutral text is shown instead of the id.
 */
export interface EmployeeLabelRow {
  employmentId: UUID;
  personId?: UUID;
  employeeNo: string;
  fullName: string;
}

const BATCH = 200;
let queue = new Map<UUID, ((row: EmployeeLabelRow | null) => void)[]>();
let timer: ReturnType<typeof setTimeout> | null = null;

async function flush() {
  const batch = queue;
  queue = new Map();
  timer = null;
  const ids = [...batch.keys()];
  for (let i = 0; i < ids.length; i += BATCH) {
    const chunk = ids.slice(i, i + BATCH);
    let found = new Map<UUID, EmployeeLabelRow>();
    try {
      const page = await http.get<{ items: EmployeeLabelRow[] }>('/people/employees', { params: { ids: chunk, size: BATCH } });
      found = new Map(page.items.map((e) => [e.employmentId, e]));
    } catch {
      // no permission or network error: the ids stay unresolved and the neutral text is shown
    }
    for (const id of chunk) batch.get(id)?.forEach((resolve) => resolve(found.get(id) ?? null));
  }
}

function loadEmployee(id: UUID): Promise<EmployeeLabelRow | null> {
  return new Promise((resolve) => {
    const waiting = queue.get(id);
    if (waiting) waiting.push(resolve);
    else queue.set(id, [resolve]);
    timer ??= setTimeout(() => void flush(), 10);
  });
}

export const employeeText = (e: { employeeNo?: string | null; fullName?: string | null }) =>
  [e.employeeNo, e.fullName].filter(Boolean).join(' – ');

/** The label of one employment; `undefined` while loading, `null` when it cannot be found or seen. */
export function useEmployeeLabel(id: UUID | null | undefined, enabled = true): string | null | undefined {
  const q = useQuery({
    queryKey: ['people', 'employee-label', id],
    queryFn: () => loadEmployee(id as UUID),
    enabled: !!id && enabled,
    staleTime: 10 * 60_000,
  });
  if (!id) return null;
  if (q.isPending) return undefined;
  return q.data ? employeeText(q.data) : null;
}

/**
 * An employment as "NV00020 – Họ tên". Pass `employeeNo` / `employeeName` when the row has them (no lookup is made).
 */
export function EmployeeName({
  id,
  employeeNo,
  employeeName,
}: {
  id: UUID | null | undefined;
  employeeNo?: string | null;
  employeeName?: string | null;
}) {
  const { t } = useTranslation();
  const inline = employeeText({ employeeNo, fullName: employeeName });
  const looked = useEmployeeLabel(id, !inline);
  if (inline) return <>{inline}</>;
  if (!id) return <Typography.Text type="secondary">—</Typography.Text>;
  if (looked === undefined) return <Typography.Text type="secondary">…</Typography.Text>;
  return looked ? <>{looked}</> : <Typography.Text type="secondary">{t('common.unknownEmployee')}</Typography.Text>;
}

/** Shown for a reference whose name cannot be found or seen, instead of its id. */
export function UnknownRef() {
  const { t } = useTranslation();
  return <Typography.Text type="secondary">{t('common.unknownRef')}</Typography.Text>;
}

/**
 * Search People's directory by name or employee number and pick an employment (value: `employmentId`). `onPick`
 * gets the whole row, e.g. to fill the person too. The current value is shown by its label, never its id.
 */
export function EmployeeSearchSelect({
  value,
  onChange,
  onPick,
  id,
}: {
  value?: UUID | null;
  onChange?: (v: UUID | null) => void;
  onPick?: (row: EmployeeLabelRow | null) => void;
  id?: string;
}) {
  const { t } = useTranslation();
  const [q, setQ] = useState('');
  const current = useEmployeeLabel(value);
  const search = useQuery({
    queryKey: ['people', 'employee-search', q],
    queryFn: () => http.get<{ items: EmployeeLabelRow[] }>('/people/employees', { params: { q: q || undefined, size: 20 } }),
    staleTime: 30_000,
  });
  const rows = search.data?.items ?? [];
  const options = rows.map((e) => ({ value: e.employmentId, label: employeeText(e) }));
  if (value && !options.some((o) => o.value === value))
    options.unshift({ value, label: current === undefined ? t('common.loading') : (current ?? t('common.unknownEmployee')) });
  return (
    <Select<UUID>
      id={id}
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={search.isFetching}
      placeholder={t('common.searchEmployee')}
      value={value ?? undefined}
      options={options}
      onChange={(v) => {
        onChange?.(v ?? null);
        onPick?.(rows.find((r) => r.employmentId === v) ?? null);
      }}
    />
  );
}
