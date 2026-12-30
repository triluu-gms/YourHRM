import { useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { LegalEntitySelect, LocationSelect, OrgUnitSelect } from '../../common';
import { useLookupLabels } from '../schedules/helpers';
import type { RosterSummary } from './api';
import { useCreateRoster, useRosters } from './queries';
import { RosterDetail } from './RosterDetail';
import { ROSTER_NS } from './i18n';

interface CreateForm {
  legalEntityId: UUID;
  orgUnitId: UUID;
  locationId?: UUID;
  period: [Dayjs, Dayjs];
  name: string;
}

/**
 * Rosters (phân ca) per org unit / location for a period (BR-ATT-017): list, create, then open one to fill, edit,
 * validate (BR-ATT-018) and publish it. `rosterId` opens the detail.
 */
export function RostersPage({ rosterId, onOpen }: { rosterId?: UUID; onOpen: (id: UUID | undefined) => void }) {
  const { t } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const labels = useLookupLabels();
  const [orgUnitId, setOrgUnitId] = useState<UUID | undefined>();
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().startOf('month').subtract(1, 'month'), dayjs().endOf('month').add(2, 'month')]);
  const [creating, setCreating] = useState(false);
  const [form] = Form.useForm<CreateForm>();
  const legalEntityId = Form.useWatch('legalEntityId', form);
  const q = useRosters({ orgUnitId, from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE) });
  const create = useCreateRoster();

  if (rosterId) return <RosterDetail id={rosterId} onBack={() => onOpen(undefined)} onOpen={onOpen} />;

  const submit = async (v: CreateForm) => {
    try {
      const r = await create.mutateAsync({
        legalEntityId: v.legalEntityId,
        orgUnitId: v.orgUnitId,
        locationId: v.locationId ?? null,
        periodStart: v.period[0].format(ISO_DATE),
        periodEnd: v.period[1].format(ISO_DATE),
        name: v.name,
      });
      fb.created();
      setCreating(false);
      form.resetFields();
      onOpen(r.roster.id);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('rosters.title')}
        subTitle={t('rosters.subtitle')}
        extra={
          <PermissionGate anyOf={P.ROSTER_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('rosters.new')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <OrgUnitSelect aria-label={tc('field.orgUnit')} placeholder={t('rosters.allUnits')} style={{ width: 320 }} value={orgUnitId} onChange={setOrgUnitId} />
          <DatePicker.RangePicker
            aria-label={t('rosters.range')}
            format={DATE_FORMAT}
            allowClear={false}
            value={range}
            onChange={(v) => {
              if (v?.[0] && v[1]) setRange([v[0], v[1]]);
            }}
          />
        </Space>
      </PageHeader>
      <DataTable<RosterSummary>
        rowKey="id"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('rosters.empty') }}
        columns={[
          { title: t('field.name'), dataIndex: 'name', render: (v: string, r) => <a onClick={() => onOpen(r.id)}>{v}</a> },
          { title: tc('field.orgUnit'), dataIndex: 'orgUnitId', render: (id: UUID) => labels.orgUnit(id) },
          { title: tc('field.location'), dataIndex: 'locationId', render: (id?: UUID | null) => labels.location(id) },
          { title: t('field.period'), key: 'period', render: (_, r) => `${formatDate(r.periodStart)} – ${formatDate(r.periodEnd)}` },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={t('status', { returnObjects: true }) as Record<string, string>} /> },
          {
            title: t('field.findings'),
            key: 'findings',
            render: (_, r) => (r.validatedAt ? t('rosters.findingCount', { count: r.findingCount ?? 0, blocking: r.blockingCount ?? 0 }) : '—'),
          },
        ]}
      />
      <Modal
        open={creating}
        title={t('rosters.new')}
        okText={tc('action.save')}
        onCancel={() => setCreating(false)}
        onOk={() => form.submit()}
        confirmLoading={create.isPending}
        destroyOnHidden
      >
        <Form<CreateForm> form={form} layout="vertical" onFinish={submit}>
          <Form.Item name="legalEntityId" label={tc('field.legalEntity')} rules={[{ required: true }]}>
            <LegalEntitySelect aria-label={tc('field.legalEntity')} />
          </Form.Item>
          <Form.Item name="orgUnitId" label={tc('field.orgUnit')} rules={[{ required: true }]}>
            <OrgUnitSelect aria-label={tc('field.orgUnit')} legalEntityId={legalEntityId} />
          </Form.Item>
          <Form.Item name="locationId" label={tc('field.location')}>
            <LocationSelect aria-label={tc('field.location')} legalEntityId={legalEntityId} />
          </Form.Item>
          <Form.Item name="period" label={t('field.period')} rules={[{ required: true }]}>
            <DatePicker.RangePicker format={DATE_FORMAT} aria-label={t('field.period')} />
          </Form.Item>
          <Form.Item name="name" label={t('field.name')} rules={[{ required: true, max: 200 }]}>
            <Input aria-label={t('field.name')} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
