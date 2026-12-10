import { Button, Card, Form, Select, Space, Typography } from 'antd';
import { SaveOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { CURRENCIES, DATE_FORMATS, LOCALES, NUMBER_FORMATS, type TenantSettings } from './opsApi';
import { useSaveTenantSettings, useTenantSettings } from './queries';
import { GOLIVE_NS } from './i18n';

const COMMON_ZONES = ['Asia/Ho_Chi_Minh', 'Asia/Bangkok', 'Asia/Singapore', 'Asia/Tokyo', 'Asia/Seoul', 'Asia/Shanghai', 'Europe/London', 'UTC'];

function timeZones(): string[] {
  const intl = Intl as unknown as { supportedValuesOf?: (k: string) => string[] };
  const all = intl.supportedValuesOf ? intl.supportedValuesOf('timeZone') : [];
  return [...new Set([...COMMON_ZONES, ...all])];
}

type SettingsForm = Omit<TenantSettings, 'version' | 'updatedAt' | 'updatedBy'>;

/** US-SAAS-006: the tenant's defaults (language, time zone, formats, currency, fiscal year, week start). */
export function TenantSettingsPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useTenantSettings();
  const save = useSaveTenantSettings();
  const fb = useFeedback();
  const canEdit = usePermission(P.TENANT_SETTINGS_UPDATE);
  const [form] = Form.useForm<SettingsForm>();
  const s = q.data;
  const submit = async () => {
    if (!s) return;
    let v: SettingsForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ body: v, version: s.version });
      fb.saved();
    } catch {
      // shown above the form
    }
  };
  return (
    <div>
      <PageHeader title={t('settings.title')} subTitle={t('settings.subTitle')} />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {!s ? (
        <DataTable data={[]} isLoading={q.isLoading} />
      ) : (
        <Card style={{ maxWidth: 720 }}>
          {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 16 }} /> : null}
          <Form<SettingsForm> key={s.version} form={form} layout="vertical" disabled={!canEdit} initialValues={s}>
            <Form.Item name="defaultLocale" label={t('settings.defaultLocale')} extra={t('settings.localeHint')}>
              <Select options={LOCALES.map((l) => ({ value: l, label: t(`settings.locale.${l}`) }))} />
            </Form.Item>
            <Form.Item name="timeZone" label={t('settings.timeZone')} rules={[{ required: true }]}>
              <Select showSearch options={timeZones().map((z) => ({ value: z, label: z }))} />
            </Form.Item>
            <Form.Item name="dateFormat" label={t('settings.dateFormat')}>
              <Select options={DATE_FORMATS.map((f) => ({ value: f, label: f }))} />
            </Form.Item>
            <Form.Item name="numberFormat" label={t('settings.numberFormat')}>
              <Select options={NUMBER_FORMATS.map((f) => ({ value: f, label: t(`settings.number.${f}`) }))} />
            </Form.Item>
            <Form.Item name="currencyCode" label={t('settings.currency')}>
              <Select options={CURRENCIES.map((c) => ({ value: c, label: c }))} />
            </Form.Item>
            <Form.Item name="fiscalYearStartMonth" label={t('settings.fiscalYearStart')}>
              <Select options={Array.from({ length: 12 }, (_, i) => ({ value: i + 1, label: t('settings.month', { m: i + 1 }) }))} />
            </Form.Item>
            <Form.Item name="weekStartDay" label={t('settings.weekStart')}>
              <Select options={Array.from({ length: 7 }, (_, i) => ({ value: i + 1, label: t(`settings.weekday.${i + 1}`) }))} />
            </Form.Item>
          </Form>
          <Space style={{ width: '100%', justifyContent: 'space-between' }} wrap>
            <Typography.Text type="secondary">{s.updatedAt ? t('settings.updatedAt', { at: formatDateTime(s.updatedAt) }) : t('settings.defaults')}</Typography.Text>
            <PermissionGate anyOf={P.TENANT_SETTINGS_UPDATE}>
              <Button type="primary" icon={<SaveOutlined />} loading={save.isPending} onClick={() => void submit()}>
                {t('settings.save')}
              </Button>
            </PermissionGate>
          </Space>
        </Card>
      )}
    </div>
  );
}
