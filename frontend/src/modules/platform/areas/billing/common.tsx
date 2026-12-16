import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem } from '@/shared/api';
import { ProblemAlert } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { PlatformRoles as R } from '../../menu';
import { BILLING_NS } from './i18n';
import type { Decimal } from './api';

/** Roles of the billing endpoints (`@RequiresPlatformRole`): reading is open to ops, changing is commercial only. */
export const BillingRoles = {
  VIEW: [R.COMMERCIAL_ADMIN, R.PLATFORM_OPS],
  EDIT: [R.COMMERCIAL_ADMIN],
} as const;

/** Problem codes of the billing endpoints translated here (`errors.<code>`), else the shared alert. */
export function BillingProblem({ error, style }: { error: unknown; style?: React.CSSProperties }) {
  const { t, i18n } = useTranslation(BILLING_NS);
  if (!error) return null;
  if (error instanceof ApiProblem && i18n.exists(`errors.${error.code}`, { ns: BILLING_NS })) {
    return <ProblemAlert error={new ApiProblem({ ...error.problem, detail: t(`errors.${error.code}`) })} style={style} />;
  }
  return <ProblemAlert error={error} style={style} />;
}

const COLOURS: Record<string, string> = {
  DRAFT: 'default',
  PENDING: 'gold',
  ISSUED: 'blue',
  SENT: 'blue',
  PAID: 'green',
  CANCELLED: 'default',
  REPLACED: 'default',
  FAILED: 'red',
  SUCCEEDED: 'green',
  UNMATCHED: 'gold',
  MATCHED: 'green',
  IGNORED: 'default',
  REVIEW: 'orange',
  PENDING_OTP: 'gold',
  PENDING_PHONE_OTP: 'gold',
  PROVISIONED: 'green',
  REJECTED: 'red',
  EXPIRED: 'default',
  LOCKED: 'red',
  PENDING_ACCEPTANCE: 'gold',
  PENDING_APPROVAL: 'orange',
  COMPLETED: 'green',
  PUBLISHED: 'green',
  RETIRED: 'default',
  ACTIVE: 'green',
  CREDIT: 'green',
  APPLIED: 'blue',
  REFUND: 'orange',
};

/** A status code of this area (`status.<CODE>`), coloured. */
export function BillingStatus({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(BILLING_NS);
  if (!status) return null;
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

export const money = (v: Decimal | null | undefined) => formatMoney(v ?? null);
