import type { ReactNode } from 'react';
import { Alert, Card, Col, Row, Typography } from 'antd';
import { FileProtectOutlined, FileTextOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate, useMe } from '@/shared/auth';
import { PageHeader } from '@/shared/components';
import { LEAVER_PATHS, LEAVER_PERMISSIONS as LP } from './api';
import { ESS_NS } from './i18n';

/**
 * Landing page of a former employee (US-SAAS-027). The session only holds Core's derived FORMER_EMPLOYEE role, so the
 * page offers the two things it may reach: Payroll's own payslips and PIT certificate pages. Each tile is shown only
 * with its permission; the backend stays authoritative.
 */
export function LeaverHomePage() {
  const { t } = useTranslation(ESS_NS);
  const me = useMe();

  const tile = (to: string, icon: ReactNode, title: string, hint: string) => (
    <Link to={to} style={{ display: 'block', height: '100%' }}>
      <Card hoverable style={{ height: '100%' }}>
        <div style={{ display: 'flex', gap: 16, alignItems: 'flex-start' }}>
          <span style={{ fontSize: 28, color: '#1f6feb' }}>{icon}</span>
          <div>
            <Typography.Title level={5} style={{ marginTop: 0 }}>
              {title}
            </Typography.Title>
            <Typography.Text type="secondary">{hint}</Typography.Text>
          </div>
        </div>
      </Card>
    </Link>
  );

  return (
    <div style={{ maxWidth: 880 }}>
      <PageHeader title={t('leaver.home.title')} subTitle={t('leaver.home.subtitle', { tenant: me.tenant.name ?? me.tenant.slug ?? '' })} />
      <Row gutter={[16, 16]}>
        <PermissionGate anyOf={LP.PAYSLIP_SELF}>
          <Col xs={24} sm={12}>
            {tile(LEAVER_PATHS.payslips, <FileTextOutlined />, t('leaver.home.payslips'), t('leaver.home.payslipsHint'))}
          </Col>
        </PermissionGate>
        <PermissionGate anyOf={LP.PIT_SELF}>
          <Col xs={24} sm={12}>
            {tile(LEAVER_PATHS.tax, <FileProtectOutlined />, t('leaver.home.tax'), t('leaver.home.taxHint'))}
          </Col>
        </PermissionGate>
      </Row>
      <Alert type="info" showIcon style={{ marginTop: 16 }} message={t('leaver.home.limited')} />
    </div>
  );
}
