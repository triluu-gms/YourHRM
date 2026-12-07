import { Tag, Tooltip } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { localizedName } from '@/shared/format';
import { ATT_NS } from './i18n';
import { usePayGroups } from './lookups';

/** A short form of an id that is still told apart: the last 8 characters (the first 8 of a UUIDv7 are its timestamp). */
function IdTag({ id }: { id: UUID }) {
  return (
    <Tooltip title={id}>
      <Tag style={{ fontFamily: 'monospace' }}>{id.slice(-8)}</Tag>
    </Tooltip>
  );
}

/**
 * An employment as "NV00020 – Lê Kiểm Thử" (FE-BUG-005/006). T&A rows carry `employeeNo` / `employeeName` from
 * People's directory in the caller's own scope; outside it they are absent and a short id is shown instead.
 */
export function EmployeeLabel({ id, employeeNo, employeeName }: { id: UUID; employeeNo?: string | null; employeeName?: string | null }) {
  if (!employeeNo && !employeeName) return <IdTag id={id} />;
  return (
    <Tooltip title={id}>
      <span>{[employeeNo, employeeName].filter(Boolean).join(' – ')}</span>
    </Tooltip>
  );
}

/** A pay group as "HQ_MONTHLY – Lương tháng văn phòng" from Payroll's list (FE-BUG-005/007); a short id without access. */
export function PayGroupName({ id }: { id: UUID | null | undefined }) {
  const { i18n } = useTranslation();
  const q = usePayGroups();
  if (!id) return null;
  const g = q.data?.find((x) => x.id === id);
  if (!g) return <IdTag id={id} />;
  const name = localizedName(g, i18n.language);
  return <span>{name ? `${g.code} – ${name}` : g.code}</span>;
}

/** The approval request of a T&amp;A request, as a link to Core's request detail (FE-BUG-008) instead of its raw id. */
export function WorkflowRequestLink({ id }: { id: UUID | null | undefined }) {
  const { t } = useTranslation(ATT_NS);
  if (!id) return null;
  return (
    <Tooltip title={id}>
      <Link to="/core/workflow/requests/$instanceId" params={{ instanceId: id }}>
        {t('workflowLink')}
      </Link>
    </Tooltip>
  );
}
