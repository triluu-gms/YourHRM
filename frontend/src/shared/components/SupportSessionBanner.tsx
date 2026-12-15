import { useEffect, useState } from 'react';
import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { currentSupportSession, onSupportSession, type SupportSessionInfo } from '@/shared/api/http';
import { formatDateTime } from '@/shared/format';

/** The current support session (from the latest response); `impersonating` set while an operator views as a user. */
export function useSupportSession(): SupportSessionInfo | null {
  const [session, setSession] = useState<SupportSessionInfo | null>(currentSupportSession);
  useEffect(() => onSupportSession(setSession), []);
  return session;
}

/**
 * Persistent banner while a platform operator works in the tenant (US-SAAS-017) or views as a user (BR-SAAS-035):
 * shown from the `X-Support-Session` header of the latest API response; not dismissible.
 */
export function SupportSessionBanner({ initial = null }: { initial?: SupportSessionInfo | null }) {
  const { t } = useTranslation();
  const [session, setSession] = useState<SupportSessionInfo | null>(initial ?? currentSupportSession());
  useEffect(() => onSupportSession(setSession), []);
  if (!session) return null;
  const mode = t(session.mode === 'READ_WRITE' ? 'supportSession.readWrite' : 'supportSession.readOnly');
  return (
    <Alert
      type={session.impersonating ? 'error' : 'warning'}
      showIcon
      banner
      role="status"
      style={{ marginBottom: 16 }}
      message={session.impersonating ? t('supportSession.impersonating', { user: session.impersonating }) : t('supportSession.active')}
      description={[
        mode,
        session.masked ? t('supportSession.masked') : t('supportSession.unmasked'),
        session.expires ? t('supportSession.expires', { at: formatDateTime(session.expires) }) : null,
        session.impersonating ? t('supportSession.blocked') : null,
      ]
        .filter(Boolean)
        .join(' · ')}
    />
  );
}
