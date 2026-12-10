import { Button, Result } from 'antd';
import { Link, useSearch } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PLATFORM_NS } from '../../../i18n';

/** A console route the operator's roles do not open. */
export function PlatformForbiddenPage() {
  const { t } = useTranslation(PLATFORM_NS);
  const search = useSearch({ strict: false }) as { roles?: string };
  const roles = (search.roles ?? '')
    .split(',')
    .filter(Boolean)
    .map((r) => t(`roles.${r}`, { defaultValue: r }))
    .join(', ');
  return (
    <Result
      status="403"
      title={t('forbidden.title')}
      subTitle={roles ? t('forbidden.detail', { roles }) : undefined}
      extra={
        <Link to="/platform">
          <Button type="primary">{t('forbidden.back')}</Button>
        </Link>
      }
    />
  );
}
