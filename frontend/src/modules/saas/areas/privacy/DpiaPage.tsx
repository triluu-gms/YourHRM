import { useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { privacyApi } from './api';
import { useDpia } from './queries';
import { download, useBilingual } from './components';
import { PRIVACY_NS } from './i18n';

/** DPIA pre-filled from the inventory, processors, security measures and hosting statement (US-SAAS-044). */
export function DpiaPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const name = useBilingual();
  const q = useDpia();
  const [busy, setBusy] = useState(false);
  const d = q.data;

  const printable = async () => {
    setBusy(true);
    try {
      await download(privacyApi.dpiaHtml, 'dpia.html');
    } catch (e) {
      feedback.failed(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('dpia.title')}
        subTitle={t('dpia.subTitle')}
        extra={
          <Button icon={<DownloadOutlined />} loading={busy} onClick={() => void printable()}>
            {t('dpia.download')}
          </Button>
        }
      />
      <ProblemAlert error={q.error} style={{ marginBottom: 12 }} />
      {d ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('dpia.controller'), value: d.tenantName },
              { label: t('dpia.generatedAt'), value: formatDateTime(d.generatedAt) },
              { label: t('inventory.hosting'), value: d.hostingLocation },
              { label: t('dpia.vendorReference'), value: d.vendorDpiaReference },
            ]}
          />
          {d.inventory.missingModules.length > 0 ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={t('inventory.missingTitle', { count: d.inventory.missingModules.length })}
              description={d.inventory.missingModules.map((m) => t(`module.${m}`, { defaultValue: m })).join(', ')}
            />
          ) : null}
          <Space direction="vertical" style={{ width: '100%' }}>
            {d.sections.map((s) => (
              <Card
                key={s.code}
                size="small"
                title={name(s.titleVi, s.titleEn)}
                extra={s.toComplete ? <Tag color="gold">{t('dpia.toComplete')}</Tag> : <Tag color="green">{t('dpia.prefilled')}</Tag>}
              >
                {s.lines.length > 0 ? (
                  <ul style={{ margin: 0, paddingLeft: 18 }}>
                    {s.lines.map((l, i) => (
                      <li key={i}>{l}</li>
                    ))}
                  </ul>
                ) : (
                  <Typography.Text type="secondary">{t('dpia.empty')}</Typography.Text>
                )}
              </Card>
            ))}
          </Space>
        </>
      ) : null}
    </div>
  );
}
