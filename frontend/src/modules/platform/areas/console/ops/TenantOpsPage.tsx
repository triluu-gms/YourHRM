import { useState } from 'react';
import { Empty, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { PageHeader } from '@/shared/components';
import { CONSOLE_NS } from '../i18n';
import { TenantPicker } from '../common';
import { TenantOpsPanel } from './TenantOpsPanel';

/** Release rings, toggles and quotas by tenant (US-SAAS-072/075, PLATFORM_OPS). */
export function TenantOpsPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const [tenantId, setTenantId] = useState<string | undefined>();
  return (
    <div>
      <PageHeader title={t('ops.tenantTitle')} subTitle={t('ops.tenantSubTitle')} />
      <Space style={{ marginBottom: 16 }}>
        <TenantPicker aria-label={t('field.tenant')} placeholder={t('field.tenant')} style={{ width: 360 }} value={tenantId} onChange={setTenantId} />
      </Space>
      {tenantId ? <TenantOpsPanel key={tenantId} tenantId={tenantId} /> : <Empty description={t('ops.pickTenant')} />}
    </div>
  );
}
