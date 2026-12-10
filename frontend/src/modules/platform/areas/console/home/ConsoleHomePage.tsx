import { Card, Col, Row, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PageHeader } from '@/shared/components';
import { PLATFORM_NS } from '../../../i18n';
import { CONSOLE_NS } from '../i18n';
import { usePlatformOperator } from '../session';
import { useConsoleInfo } from '../queries';
import { ConsoleProblem } from '../common';

/** Console sections of `GET /platform/console` that open a screen of this slice. */
const SECTION_PATHS: Record<string, string> = {
  tenants: '/platform/tenants',
  commercial: '/platform/tenants',
  ops: '/platform/ops/jobs',
  support: '/platform/support/grants',
  'legal-packs': '/platform/legal-packs',
  'master-data': '/platform/master-data',
  audit: '/platform/audit',
};

/**
 * Console overview (US-SAAS-013): who is signed in, with which roles, and the back-office sections those roles open,
 * as the backend computes them (`GET /api/v1/platform/console`).
 */
export function ConsoleHomePage() {
  const { t, i18n } = useTranslation(CONSOLE_NS);
  const operator = usePlatformOperator();
  const info = useConsoleInfo();
  const en = i18n.language.startsWith('en');
  return (
    <div>
      <PageHeader
        title={t('home.title', { name: operator.name || operator.username || '' })}
        subTitle={t('home.subTitle')}
      />
      <Card size="small" title={t('home.roles')} style={{ marginBottom: 16 }}>
        <Space wrap>
          {operator.roles.length === 0 ? <Typography.Text type="secondary">{t('home.noRoles')}</Typography.Text> : null}
          {operator.roles.map((r) => (
            <Tag key={r} color="purple" title={r}>
              {t(`roles.${r}`, { ns: PLATFORM_NS, defaultValue: r })}
            </Tag>
          ))}
        </Space>
      </Card>
      <ConsoleProblem error={info.error} style={{ marginBottom: 16 }} />
      <Typography.Title level={5}>{t('home.sections')}</Typography.Title>
      <Row gutter={[16, 16]}>
        {(info.data?.menu ?? []).map((m) => {
          const path = SECTION_PATHS[m.key];
          const label = en ? m.labelEn : m.labelVi;
          return (
            <Col key={m.key} xs={24} md={12} xl={8}>
              <Card size="small" title={path ? <Link to={path}>{label}</Link> : label}>
                <Space wrap size={4}>
                  {m.roles.map((r) => (
                    <Tag key={r}>{t(`roles.${r}`, { ns: PLATFORM_NS, defaultValue: r })}</Tag>
                  ))}
                </Space>
              </Card>
            </Col>
          );
        })}
      </Row>
      {info.data && info.data.menu.length === 0 ? (
        <Typography.Paragraph type="secondary">{t('home.noSections')}</Typography.Paragraph>
      ) : null}
    </div>
  );
}
