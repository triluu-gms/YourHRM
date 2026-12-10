import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { EmployeeName, UnknownRef } from '@/shared/components';
import { localizedName } from '@/shared/format';
import { ATT_NS } from './i18n';
import { usePayGroups } from './lookups';

/**
 * An employment as "NV00020 – Lê Kiểm Thử" (FE-BUG-005/006). T&A rows carry `employeeNo` / `employeeName` from
 * People's directory in the caller's own scope; when absent the label is looked up by id. Never shows the id.
 */
export function EmployeeLabel({ id, employeeNo, employeeName }: { id: UUID; employeeNo?: string | null; employeeName?: string | null }) {
  return <EmployeeName id={id} employeeNo={employeeNo} employeeName={employeeName} />;
}

/** A pay group as "HQ_MONTHLY – Lương tháng văn phòng" from Payroll's list (FE-BUG-005/007); nothing found shows a neutral text. */
export function PayGroupName({ id }: { id: UUID | null | undefined }) {
  const { i18n } = useTranslation();
  const q = usePayGroups();
  if (!id) return null;
  const g = q.data?.find((x) => x.id === id);
  if (!g) return q.isPending ? null : <UnknownRef />;
  const name = localizedName(g, i18n.language);
  return <span>{name ? `${g.code} – ${name}` : g.code}</span>;
}

/** The approval request of a T&amp;A request, as a link to Core's request detail (FE-BUG-008) instead of its raw id. */
export function WorkflowRequestLink({ id }: { id: UUID | null | undefined }) {
  const { t } = useTranslation(ATT_NS);
  if (!id) return null;
  return (
    <Link to="/core/workflow/requests/$instanceId" params={{ instanceId: id }}>
      {t('workflowLink')}
    </Link>
  );
}

/** A payroll run that holds or consumed an attendance result, as a link to Payroll's run page instead of its id. */
export function PayrollRunLink({ id }: { id: UUID | null | undefined }) {
  const { t } = useTranslation(ATT_NS);
  if (!id) return null;
  return (
    <Link to="/payroll/runs/$runId" params={{ runId: id }}>
      {t('payrollRunLink')}
    </Link>
  );
}
