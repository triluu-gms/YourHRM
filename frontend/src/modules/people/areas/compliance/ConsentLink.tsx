import { Button } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import './i18n';

/**
 * BR-PPL-151: People never stores consent; the consents per purpose (religion, party / youth-union membership) are
 * recorded and withdrawn on SaaS's consent screen (US-SAAS-041). Path and permission are SaaS's
 * (`PRIVACY_PATHS.consents`, `SaasPermissions.PRIVACY_VIEW`), repeated here because a module never imports another.
 */
export const CONSENTS_PATH = '/saas/privacy/consents';
export const PRIVACY_VIEW_PERMISSION = 'saas.privacy.view';

/** Opens the person's consents (record / withdraw per purpose) for users who may see the consent register. */
export function ConsentLink({ personId }: { personId: UUID }) {
  const { t } = useTranslation('people-compliance');
  return (
    <PermissionGate anyOf={PRIVACY_VIEW_PERMISSION}>
      <Link to={CONSENTS_PATH} search={{ person: personId }}>
        <Button size="small" icon={<SafetyCertificateOutlined />}>
          {t('statuses.manageConsent')}
        </Button>
      </Link>
    </PermissionGate>
  );
}
