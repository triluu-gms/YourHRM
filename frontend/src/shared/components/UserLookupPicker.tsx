import { useQuery } from '@tanstack/react-query';
import { useEffect, useState, type CSSProperties } from 'react';
import { Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '../api';

/**
 * Core's user lookup (CORE-P2-41, `GET /core/users/lookup?q=&limit=`): any signed-in user may find ACTIVE users of
 * the tenant by display name, accent-insensitive ("nguyen van a" finds "Nguyễn Văn A"). Only minimal fields come
 * back: no login, e-mail or other personal data. Queries shorter than 2 characters return nothing; `limit` defaults
 * to 20, at most 50. Lives in `shared` (like `EmployeeName`) so every module can offer the picker, e.g. People's MSS
 * delegate picker (ADR-0013: a module never imports another module).
 */
export interface UserLookupItem {
  userId: UUID;
  displayName: string;
  jobTitleName?: string | null;
  orgUnitName?: string | null;
}

export const USER_LOOKUP_MIN_QUERY = 2;
export const USER_LOOKUP_DEFAULT_LIMIT = 20;
export const USER_LOOKUP_MAX_LIMIT = 50;

/** `GET /core/users/lookup`; resolves to `[]` without calling the server for a query under 2 characters. */
export async function lookupUsers(q: string, limit = USER_LOOKUP_DEFAULT_LIMIT): Promise<UserLookupItem[]> {
  const query = q.trim();
  if (query.length < USER_LOOKUP_MIN_QUERY) return [];
  return http.get<UserLookupItem[]>('/core/users/lookup', {
    params: { q: query, limit: Math.max(1, Math.min(limit, USER_LOOKUP_MAX_LIMIT)) },
  });
}

/** The query, applied after the user stops typing for `delay` ms. */
function useDebounced(value: string, delay: number) {
  const [current, setCurrent] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setCurrent(value), delay);
    return () => clearTimeout(timer);
  }, [value, delay]);
  return current;
}

/** React Query wrapper of {@link lookupUsers} (disabled under 2 characters). */
export function useUserLookup(q: string, limit = USER_LOOKUP_DEFAULT_LIMIT) {
  const query = q.trim();
  return useQuery({
    queryKey: ['core', 'user-lookup', query, limit],
    queryFn: () => lookupUsers(query, limit),
    enabled: query.length >= USER_LOOKUP_MIN_QUERY,
    staleTime: 30_000,
  });
}

/** "Nguyễn Văn An · Nhân viên KD · Phòng Kinh doanh" (the parts that are known). */
export function userLookupLabel(u: Pick<UserLookupItem, 'displayName' | 'jobTitleName' | 'orgUnitName'>): string {
  return [u.displayName, u.jobTitleName, u.orgUnitName].filter(Boolean).join(' · ');
}

/**
 * Searchable single-user select over {@link lookupUsers} (value: `userId`), for forms (`Form.Item` value/onChange).
 * `onPick` gets the whole item. A value set from outside (e.g. editing a saved delegation) is shown with
 * `valueLabel`, never as an id. `excludeUserIds` hides users from the options (e.g. the signed-in user).
 */
export function UserLookupPicker({
  value,
  onChange,
  onPick,
  valueLabel,
  excludeUserIds,
  limit,
  id,
  placeholder,
  disabled,
  allowClear = true,
  style,
}: {
  value?: UUID | null;
  onChange?: (value: UUID | undefined) => void;
  onPick?: (user: UserLookupItem | undefined) => void;
  valueLabel?: string;
  excludeUserIds?: UUID[];
  limit?: number;
  id?: string;
  placeholder?: string;
  disabled?: boolean;
  allowClear?: boolean;
  style?: CSSProperties;
}) {
  const { t } = useTranslation();
  const [typed, setTyped] = useState('');
  const q = useDebounced(typed, 250);
  const [picked, setPicked] = useState<UserLookupItem | undefined>();
  const search = useUserLookup(q, limit);
  const rows = (search.data ?? []).filter((u) => !excludeUserIds?.includes(u.userId));
  const options = rows.map((u) => ({
    value: u.userId,
    label: u.displayName,
    title: userLookupLabel(u),
    detail: [u.jobTitleName, u.orgUnitName].filter(Boolean).join(' · '),
  }));
  // the current value keeps its label while nobody types (while typing, "not found" must be able to show)
  if (value && !typed.trim() && !options.some((o) => o.value === value)) {
    const known = picked?.userId === value ? picked.displayName : valueLabel;
    options.unshift({ value, label: known ?? t('common.unknownRef'), title: known ?? '', detail: '' });
  }
  const searching = q.trim().length >= USER_LOOKUP_MIN_QUERY;
  return (
    <Select<UUID>
      id={id}
      showSearch
      allowClear={allowClear}
      disabled={disabled}
      filterOption={false}
      searchValue={typed}
      onSearch={setTyped}
      loading={search.isFetching}
      placeholder={placeholder ?? t('common.searchUser')}
      notFoundContent={searching && !search.isFetching ? t('common.noUsersFound') : null}
      value={value ?? undefined}
      options={options}
      optionRender={(o) => (
        <div>
          <div>{o.data.label}</div>
          {o.data.detail ? (
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              {o.data.detail}
            </Typography.Text>
          ) : null}
        </div>
      )}
      onChange={(v) => {
        const user = rows.find((r) => r.userId === v);
        setPicked(user);
        setTyped('');
        onChange?.(v ?? undefined);
        onPick?.(user);
      }}
      style={style ?? { width: '100%' }}
    />
  );
}
