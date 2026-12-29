import { useState } from 'react';
import { Button, Form, Input, InputNumber, Select, Tag } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { LegalEntitySelect, LocationSelect } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import type { GeofenceRequest, GeofenceView, Wifi } from './api';
import { useGeofences, useSaveGeofence } from './queries';
import { CAPTURE_NS } from './i18n';

/** `SSID` or `SSID | BSSID` per line ↔ Wi-Fi rows. */
export function parseWifi(text: string): Wifi[] {
  return text
    .split('\n')
    .map((l) => l.trim())
    .filter(Boolean)
    .map((l) => {
      const [a = '', b] = l.split('|').map((x) => x.trim());
      const mac = /^([0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}$/;
      if (b !== undefined) return { ssid: a || null, bssid: b || null };
      return mac.test(a) ? { ssid: null, bssid: a } : { ssid: a, bssid: null };
    });
}

export const formatWifi = (w: Wifi[]) => w.map((x) => (x.bssid ? `${x.ssid ?? ''} | ${x.bssid}` : (x.ssid ?? ''))).join('\n');

interface FormValues {
  code: string;
  name: string;
  legalEntityId: string;
  locationId?: string | null;
  latitude?: number | null;
  longitude?: number | null;
  radiusM?: number | null;
  status: string;
  wifi?: string;
}

/** Check-in zones (BR-ATT-023): centre + radius per legal entity / location and the allowed office Wi-Fi. */
export function GeofencesPage() {
  const { t } = useTranslation(CAPTURE_NS);
  const q = useGeofences();
  const canEdit = usePermission(P.GEOFENCE_UPDATE);
  const [editing, setEditing] = useState<GeofenceView | 'new' | null>(null);

  return (
    <div>
      <PageHeader
        title={t('geofence.title')}
        subTitle={t('geofence.subtitle')}
        extra={
          canEdit ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('geofence.add')}
            </Button>
          ) : null
        }
      />
      <DataTable<GeofenceView>
        rowKey="id"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('geofence.empty') }}
        columns={[
          { title: t('geofence.code'), dataIndex: 'code' },
          { title: t('geofence.name'), dataIndex: 'name' },
          {
            title: `${t('geofence.latitude')}, ${t('geofence.longitude')}`,
            key: 'centre',
            render: (_, g) => (g.latitude != null ? `${g.latitude}, ${g.longitude}` : '—'),
          },
          { title: t('geofence.radius'), dataIndex: 'radiusM', align: 'right' },
          { title: t('geofence.wifi'), dataIndex: 'wifi', render: (w: Wifi[]) => w.map((x) => x.ssid ?? x.bssid).join(', ') },
          {
            title: t('geofence.status'),
            dataIndex: 'status',
            render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'default'}>{t(s === 'ACTIVE' ? 'geofence.active' : 'geofence.inactive')}</Tag>,
          },
          ...(canEdit
            ? [
                {
                  key: 'actions',
                  render: (_: unknown, g: GeofenceView) => (
                    <Button size="small" icon={<EditOutlined />} aria-label={t('geofence.edit')} onClick={() => setEditing(g)} />
                  ),
                },
              ]
            : []),
        ]}
      />
      {editing ? <GeofenceDrawer zone={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

function GeofenceDrawer({ zone, onClose }: { zone: GeofenceView | null; onClose: () => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const [form] = Form.useForm<FormValues>();
  const save = useSaveGeofence();
  const fb = useFeedback();
  const le = Form.useWatch('legalEntityId', form);

  const submit = async () => {
    const v = await form.validateFields();
    const body: GeofenceRequest = {
      code: v.code.trim().toUpperCase(),
      name: v.name.trim(),
      legalEntityId: v.legalEntityId,
      locationId: v.locationId ?? null,
      latitude: v.latitude ?? null,
      longitude: v.longitude ?? null,
      radiusM: v.radiusM ?? null,
      status: v.status,
      wifi: parseWifi(v.wifi ?? ''),
      ...(zone ? { version: zone.version } : {}),
    };
    try {
      await save.mutateAsync({ id: zone?.id, body });
      fb.done();
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={zone ? t('geofence.edit') : t('geofence.add')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={
          zone
            ? { ...zone, wifi: formatWifi(zone.wifi) }
            : { status: 'ACTIVE', radiusM: 150 }
        }
      >
        <Form.Item name="code" label={t('geofence.code')} rules={[{ required: true, pattern: /^[A-Za-z0-9_.-]{1,40}$/ }]}>
          <Input aria-label={t('geofence.code')} />
        </Form.Item>
        <Form.Item name="name" label={t('geofence.name')} rules={[{ required: true, max: 200 }]}>
          <Input aria-label={t('geofence.name')} />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true }]}>
          <LegalEntitySelect aria-label={t('field.legalEntity')} />
        </Form.Item>
        <Form.Item name="locationId" label={t('field.location')}>
          <LocationSelect legalEntityId={le} allowClear aria-label={t('field.location')} />
        </Form.Item>
        <Form.Item name="latitude" label={t('geofence.latitude')}>
          <InputNumber aria-label={t('geofence.latitude')} min={-90} max={90} step={0.000001} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="longitude" label={t('geofence.longitude')}>
          <InputNumber aria-label={t('geofence.longitude')} min={-180} max={180} step={0.000001} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="radiusM" label={t('geofence.radius')} extra={t('geofence.radiusHelp')}>
          <InputNumber aria-label={t('geofence.radius')} min={10} max={5000} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="wifi" label={t('geofence.wifi')} extra={t('geofence.wifiHelp')}>
          <Input.TextArea aria-label={t('geofence.wifi')} rows={3} />
        </Form.Item>
        <Form.Item name="status" label={t('geofence.status')}>
          <Select
            aria-label={t('geofence.status')}
            options={[
              { value: 'ACTIVE', label: t('geofence.active') },
              { value: 'INACTIVE', label: t('geofence.inactive') },
            ]}
          />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
