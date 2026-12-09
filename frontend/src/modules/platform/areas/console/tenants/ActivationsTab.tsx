import { MailOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import type { Activation } from '../api';
import { useActivations, useResendActivation } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, ConsoleStatus, useConsoleFeedback } from '../common';

/**
 * Owner activation links of a tenant (US-SAAS-005): single-use, time-limited, MFA enrolment required. COMMERCIAL_ADMIN
 * resends the link; the previous pending link stops counting.
 */
export function ActivationsTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useActivations(tenantId);
  const resend = useResendActivation(tenantId);
  const feedback = useConsoleFeedback();
  const onResend = async () => {
    try {
      await resend.mutateAsync();
      feedback.done(t('activation.resent'));
    } catch {
      // shown below
    }
  };
  return (
    <div>
      <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
        <ConfirmButton
          type="primary"
          icon={<MailOutlined />}
          loading={resend.isPending}
          title={t('activation.resendConfirm')}
          onConfirm={onResend}
          style={{ marginBottom: 12 }}
        >
          {t('activation.resend')}
        </ConfirmButton>
      </PlatformRoleGate>
      <ConsoleProblem error={resend.error} style={{ marginBottom: 12 }} />
      <DataTable<Activation>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.email'), dataIndex: 'email' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsoleStatus status={s} /> },
          { title: t('activation.sentAt'), dataIndex: 'sentAt', render: (d?: string | null) => formatDateTime(d) },
          { title: t('activation.expiresAt'), dataIndex: 'expiresAt', render: (d?: string | null) => formatDateTime(d) },
          { title: t('activation.activatedAt'), dataIndex: 'activatedAt', render: (d?: string | null) => formatDateTime(d) },
        ]}
      />
    </div>
  );
}

