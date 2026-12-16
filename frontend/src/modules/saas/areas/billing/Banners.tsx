import { Alert, Badge, Button, Popconfirm, Space, Tooltip } from 'antd';
import { WalletOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { hasPermission, useMeOptional } from '@/shared/auth';
import { ProblemAlert } from '@/shared/components';
import { formatDate, formatMoney, today } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { daysUntil } from './api';
import { useOverdue, useRemoveSampleData, useTrial, useTransfers } from './queries';
import { BILLING_NS } from './i18n';
import { BILLING_PATHS } from './paths';

/** The trial dates and the sample data of a trial tenant (BR-SAAS-005, D-dev1-16). */
export function TrialBanner({ canEdit }: { canEdit: boolean }) {
  const { t } = useTranslation(BILLING_NS);
  const q = useTrial();
  const remove = useRemoveSampleData();
  const trial = q.data;
  if (!trial || trial.convertedAt) return null;
  const left = daysUntil(trial.trialEndsOn, today());
  const expired = !!trial.expiredOn || left < 0;
  const samples = trial.sampleStatus === 'LOADED' || trial.sampleStatus === 'PARTIAL';
  return (
    <Alert
      type={expired ? 'error' : left <= 3 ? 'warning' : 'info'}
      showIcon
      style={{ marginBottom: 16 }}
      message={expired ? t('trial.expired', { purgeOn: formatDate(trial.purgeOn) }) : t('trial.daysLeft', { count: left, endsOn: formatDate(trial.trialEndsOn) })}
      description={
        <Space direction="vertical">
          {expired ? t('trial.convertHint') : t('trial.hint')}
          {remove.error ? <ProblemAlert error={remove.error} /> : null}
          {samples && canEdit ? (
            <Popconfirm title={t('trial.removeConfirm')} okText={t('action.confirm')} cancelText={t('action.cancel')} onConfirm={() => remove.mutate()}>
              <Button size="small" loading={remove.isPending}>
                {t('trial.removeSamples')}
              </Button>
            </Popconfirm>
          ) : null}
          {trial.sampleStatus === 'LOADING' ? t('trial.samplesLoading') : null}
          {trial.sampleStatus === 'REMOVED' ? t('trial.samplesRemoved') : null}
        </Space>
      }
    />
  );
}

/** From D+15 on the oldest unpaid invoice (D-dev1-13): what is overdue and what happens next. */
export function OverdueBanner() {
  const { t } = useTranslation(BILLING_NS);
  const q = useOverdue();
  const b = q.data;
  if (!b) return null;
  return (
    <Alert
      type={b.level === 'WARNING' ? 'warning' : 'error'}
      showIcon
      style={{ marginBottom: 16 }}
      message={t(`overdue.${b.level}`, { invoiceNo: b.invoiceNo, days: b.daysOverdue, balance: formatMoney(b.balance) })}
      action={
        <Link to={BILLING_PATHS.invoices}>
          <Button size="small" type="primary">
            {t('overdue.pay')}
          </Button>
        </Link>
      }
    />
  );
}

/**
 * Header icon: an overdue invoice or a trial ending (owners with `saas.billing.view`), or an ownership offer
 * addressed to the signed-in user.
 */
export function BillingHeaderWidget() {
  const { t } = useTranslation(BILLING_NS);
  const me = useMeOptional();
  const canView = hasPermission(me.data, P.BILLING_VIEW);
  const overdue = useOverdue(canView);
  const trial = useTrial(canView);
  const offers = useTransfers(!!me.data);
  const myId = me.data?.user.id;
  const offer = (offers.data ?? []).some((o) => o.status === 'PENDING_ACCEPTANCE' && o.toUserId === myId);
  const trialEnding = !!trial.data && !trial.data.convertedAt && daysUntil(trial.data.trialEndsOn, today()) <= 7;
  const count = (overdue.data ? 1 : 0) + (trialEnding ? 1 : 0) + (offer ? 1 : 0);
  if (count === 0) return null;
  const to = offer ? BILLING_PATHS.ownership : overdue.data ? BILLING_PATHS.invoices : BILLING_PATHS.subscription;
  return (
    <Tooltip title={t('widget.title')}>
      <Link to={to} aria-label={t('widget.title')}>
        <Badge count={count} size="small">
          <WalletOutlined style={{ fontSize: 18 }} />
        </Badge>
      </Link>
    </Tooltip>
  );
}
