import { Alert, Space, Switch, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { pick } from './api';
import type { ToggleView } from './opsApi';
import { useChooseToggle, useToggles } from './queries';
import { GOLIVE_NS } from './i18n';

/** US-SAAS-072: the calculation toggles that affect the tenant, its release ring, and the early opt-in where allowed. */
export function FeatureTogglesPage() {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const q = useToggles();
  const choose = useChooseToggle();
  const canChoose = usePermission(P.FEATURE_TOGGLE_UPDATE);
  const fb = useFeedback();
  const toggle = async (key: string, optIn: boolean) => {
    try {
      await choose.mutateAsync({ key, optIn });
      fb.saved(optIn ? t('toggles.optedIn') : t('toggles.optedOut'));
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <div>
      <PageHeader title={t('toggles.title')} subTitle={t('toggles.subTitle')} />
      {q.data ? (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('toggles.ring', { ring: t(`ring.${q.data.ring}`, { defaultValue: q.data.ring }) })}
          description={q.data.ringReason ?? undefined}
        />
      ) : null}
      <DataTable<ToggleView>
        rowKey="key"
        data={q.data?.toggles ?? []}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('toggles.empty') }}
        columns={[
          {
            title: t('toggles.toggle'),
            dataIndex: 'key',
            render: (k: string, x) => (
              <Space direction="vertical" size={0}>
                <span>{pick(i18n.language, x.descriptionVi, x.descriptionEn) || k}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  <code>{k}</code> · {t(`module.${x.module}`, { defaultValue: x.module })}
                </Typography.Text>
              </Space>
            ),
          },
          { title: t('toggles.rings'), dataIndex: 'rings', render: (r: string[]) => r.map((x) => <Tag key={x}>{t(`ring.${x}`, { defaultValue: x })}</Tag>) },
          { title: t('toggles.effectiveFrom'), dataIndex: 'effectiveFrom', render: (d?: string | null) => formatDate(d) },
          {
            title: t('toggles.state'),
            dataIndex: 'on',
            render: (on: boolean, x) => (
              <Space size={4}>
                <Tag color={on ? 'green' : 'default'}>{on ? t('toggles.on') : t('toggles.off')}</Tag>
                <Typography.Text type="secondary">{t(`toggleReason.${x.reason}`, { defaultValue: x.reason })}</Typography.Text>
              </Space>
            ),
          },
          {
            title: t('toggles.optIn'),
            dataIndex: 'optedIn',
            render: (opted: boolean, x) =>
              x.optInAllowed ? (
                <Switch
                  aria-label={t('toggles.optInOf', { key: x.key })}
                  checked={opted}
                  disabled={!canChoose}
                  loading={choose.isPending && choose.variables?.key === x.key}
                  onChange={(v) => void toggle(x.key, v)}
                />
              ) : (
                <Typography.Text type="secondary">{t('toggles.noOptIn')}</Typography.Text>
              ),
          },
        ]}
      />
    </div>
  );
}
