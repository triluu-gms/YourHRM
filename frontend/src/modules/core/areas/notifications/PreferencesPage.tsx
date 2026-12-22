import { Alert, Button, Card, Checkbox, Form, Select, Space, Switch, Table, Tag, TimePicker } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { channelLabel } from './widgets';
import { NOTIFICATIONS_NS } from './i18n';
import { useMyPreferences, useUpdatePreferences, type CategoryPreference, type DeliverySettings } from './p2Api';
import { NOTIFICATIONS_P2_NS } from './p2i18n';

const TIME = 'HH:mm';
const toTime = (v?: string | null): Dayjs | null => (v ? dayjs(v, v.length > 5 ? 'HH:mm:ss' : TIME) : null);
const fromTime = (v?: Dayjs | null): string | null => (v ? v.format(TIME) : null);

/** Why a category choice cannot be saved, or null (mirrors `NotificationPreferenceService.update`). */
export function preferenceProblem(c: Pick<CategoryPreference, 'mandatory' | 'channels' | 'digest'>): 'mandatory' | 'digest' | null {
  if (c.mandatory && c.channels.length === 0) return 'mandatory';
  if (c.mandatory && c.digest) return 'digest';
  return null;
}

interface SettingsForm {
  quietFrom?: Dayjs | null;
  quietTo?: Dayjs | null;
  digestTime?: Dayjs | null;
  fallbackChannel?: string | null;
}

/** The caller's notification preferences (BR-CORE-072) and delivery settings (BR-CORE-073). */
export function PreferencesPage() {
  const { t } = useTranslation(NOTIFICATIONS_P2_NS);
  const { t: tn } = useTranslation(NOTIFICATIONS_NS);
  const fb = useFeedback();
  const prefs = useMyPreferences();
  const update = useUpdatePreferences();
  // the caller's unsaved changes per category, on top of the server state
  const [edits, setEdits] = useState<Record<string, Partial<CategoryPreference>>>({});
  const rows = (prefs.data?.categories ?? []).map((r) => ({ ...r, ...edits[r.category] }));
  const [form] = Form.useForm<SettingsForm>();

  useEffect(() => {
    if (!prefs.data) return;
    const s = prefs.data.settings;
    form.setFieldsValue({
      quietFrom: toTime(s.quietFrom),
      quietTo: toTime(s.quietTo),
      digestTime: toTime(s.digestTime) ?? dayjs('08:00', TIME),
      fallbackChannel: s.fallbackChannel ?? null,
    });
  }, [prefs.data, form]);

  const change = (category: string, patch: Partial<CategoryPreference>) =>
    setEdits((all) => ({ ...all, [category]: { ...all[category], ...patch } }));
  const invalid = rows.some((r) => preferenceProblem(r) !== null);

  const save = async () => {
    const v = form.getFieldsValue();
    const settings: DeliverySettings = {
      quietFrom: fromTime(v.quietFrom),
      quietTo: fromTime(v.quietTo),
      digestTime: fromTime(v.digestTime) ?? '08:00',
      fallbackChannel: v.fallbackChannel ?? null,
    };
    try {
      await update.mutateAsync({
        categories: rows.map((r) => ({ category: r.category, channels: r.channels, digest: r.digest })),
        settings,
      });
      setEdits({});
      fb.done(t('preferences.saved'));
    } catch {
      /* ProblemAlert below */
    }
  };

  return (
    <div>
      <PageHeader title={t('preferences.title')} subTitle={t('preferences.subtitle')} />
      {prefs.error ? <ProblemAlert error={prefs.error} /> : null}
      {update.error ? <ProblemAlert error={update.error} /> : null}
      <Card title={t('preferences.categories')} style={{ marginBottom: 16 }}>
        <Table<CategoryPreference>
          rowKey="category"
          pagination={false}
          loading={prefs.isLoading}
          dataSource={rows}
          columns={[
            {
              title: t('preferences.field.category'),
              key: 'category',
              render: (_, r) => (
                <Space>
                  <span>{t(`preferences.category.${r.category}`, { defaultValue: r.category })}</span>
                  {r.mandatory ? <Tag color="red">{t('preferences.mandatory')}</Tag> : null}
                </Space>
              ),
            },
            {
              title: t('preferences.field.channels'),
              key: 'channels',
              render: (_, r) => (
                <Checkbox.Group
                  aria-label={t('preferences.channelsOf', { category: r.category })}
                  value={r.channels}
                  onChange={(v) => change(r.category, { channels: v as string[] })}
                  options={r.availableChannels.map((c) => ({ value: c, label: channelLabel(tn, c) }))}
                />
              ),
            },
            {
              title: t('preferences.field.digest'),
              key: 'digest',
              render: (_, r) => (
                <Switch
                  size="small"
                  aria-label={t('preferences.digestOf', { category: r.category })}
                  checked={r.digest}
                  disabled={r.mandatory || !r.channels.includes('EMAIL')}
                  onChange={(digest) => change(r.category, { digest })}
                />
              ),
            },
            {
              key: 'problem',
              render: (_, r) => {
                const p = preferenceProblem(r);
                return p ? <Tag color="red">{t(`preferences.problem.${p}`)}</Tag> : null;
              },
            },
          ]}
        />
      </Card>
      <Card title={t('preferences.delivery')} style={{ marginBottom: 16 }}>
        <Form<SettingsForm> form={form} layout="inline">
          <Form.Item name="quietFrom" label={t('preferences.field.quietFrom')}>
            <TimePicker format={TIME} minuteStep={15} />
          </Form.Item>
          <Form.Item name="quietTo" label={t('preferences.field.quietTo')}>
            <TimePicker format={TIME} minuteStep={15} />
          </Form.Item>
          <Form.Item name="digestTime" label={t('preferences.field.digestTime')}>
            <TimePicker format={TIME} minuteStep={15} allowClear={false} />
          </Form.Item>
          <Form.Item name="fallbackChannel" label={t('preferences.field.fallbackChannel')}>
            <Select
              allowClear
              style={{ width: 160 }}
              placeholder={channelLabel(tn, 'IN_APP')}
              options={['IN_APP', 'EMAIL'].map((c) => ({ value: c, label: channelLabel(tn, c) }))}
            />
          </Form.Item>
        </Form>
        <Alert type="info" showIcon style={{ marginTop: 12 }} message={t('preferences.quietHint')} />
      </Card>
      <Button type="primary" onClick={() => void save()} loading={update.isPending} disabled={invalid}>
        {t('preferences.save')}
      </Button>
    </div>
  );
}
