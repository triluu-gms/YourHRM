import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { StdDayMethod } from './api';
import { GROUPS_NS } from './i18n';

export function StdDayLabel({ method, value }: { method: StdDayMethod; value?: number | null }) {
  const { t } = useTranslation(GROUPS_NS);
  return (
    <>
      {t(`stdDayMethod.${method}`)}
      {value != null ? ` (${value})` : ''}
    </>
  );
}

/** Calendar warnings are codes (e.g. `no-holiday-calendar`); unknown codes show as they are. */
export function WarningTags({ codes }: { codes: string[] }) {
  const { t } = useTranslation(GROUPS_NS);
  return (
    <>
      {codes.map((c) => (
        <Tag key={c} color="orange">
          {t(`warning.${c}`, { defaultValue: c })}
        </Tag>
      ))}
    </>
  );
}
