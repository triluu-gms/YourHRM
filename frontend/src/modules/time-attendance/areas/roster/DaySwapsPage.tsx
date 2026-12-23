import { useState } from 'react';
import { Button, Checkbox, DatePicker, Empty, Form, Input, Modal, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, localizedName } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { LegalEntitySelect, LocationSelect } from '../../common';
import { useLookupLabels } from '../schedules/helpers';
import type { DaySwap } from './api';
import { useDaySwapActions, useDaySwaps } from './queries';
import { ROSTER_NS } from './i18n';

interface SwapForm {
  locationId?: UUID;
  employeeCategoryCode?: string;
  offDate: Dayjs;
  workDate: Dayjs;
  nameVi: string;
  nameEn?: string;
  reasonText: string;
  legalRef?: string;
}

/** Day swaps with a make-up working day per legal entity (BR-ATT-004, hoán đổi ngày làm việc). */
export function DaySwapsPage() {
  const { t, i18n } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const labels = useLookupLabels();
  const canUpdate = usePermission(P.DAY_SWAP_UPDATE);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [year, setYear] = useState<Dayjs>(dayjs());
  const [includeCancelled, setIncludeCancelled] = useState(false);
  const [creating, setCreating] = useState(false);
  const [cancelling, setCancelling] = useState<DaySwap | null>(null);
  const [form] = Form.useForm<SwapForm>();
  const [cancelForm] = Form.useForm<{ reason: string }>();
  const q = useDaySwaps({
    legalEntityId,
    from: year.startOf('year').format(ISO_DATE),
    to: year.endOf('year').format(ISO_DATE),
    includeCancelled,
  });
  const act = useDaySwapActions();

  return (
    <div>
      <PageHeader
        title={t('daySwaps.title')}
        subTitle={t('daySwaps.subtitle')}
        extra={
          <PermissionGate anyOf={P.DAY_SWAP_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} disabled={!legalEntityId} onClick={() => setCreating(true)}>
              {t('daySwaps.new')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={tc('field.legalEntity')} style={{ width: 320 }} value={legalEntityId} onChange={setLegalEntityId} />
          <DatePicker picker="year" aria-label={t('daySwaps.year')} allowClear={false} value={year} onChange={(d) => d && setYear(d)} />
          <Checkbox checked={includeCancelled} onChange={(e) => setIncludeCancelled(e.target.checked)}>
            {t('daySwaps.includeCancelled')}
          </Checkbox>
        </Space>
      </PageHeader>
      {!legalEntityId ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('daySwaps.pickLegalEntity')} />
      ) : (
        <DataTable<DaySwap>
          rowKey="id"
          data={q.data}
          isLoading={q.isLoading}
          error={q.error}
          locale={{ emptyText: t('daySwaps.empty') }}
          columns={[
            { title: t('field.name'), key: 'name', render: (_, s) => localizedName(s, i18n.language) },
            { title: t('daySwaps.offDate'), dataIndex: 'offDate', render: (d: string) => formatDate(d) },
            { title: t('daySwaps.workDate'), dataIndex: 'workDate', render: (d: string) => formatDate(d) },
            { title: tc('field.location'), dataIndex: 'locationId', render: (id?: UUID | null) => labels.location(id) || t('daySwaps.all') },
            { title: t('daySwaps.category'), dataIndex: 'employeeCategoryCode', render: (v?: string | null) => v ?? t('daySwaps.all') },
            { title: tc('field.reason'), dataIndex: 'reasonText' },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
            ...(canUpdate
              ? [
                  {
                    title: tc('field.actions'),
                    key: 'actions',
                    render: (_: unknown, s: DaySwap) =>
                      s.status === 'ACTIVE' ? (
                        <Button size="small" danger onClick={() => setCancelling(s)}>
                          {tc('action.cancel')}
                        </Button>
                      ) : (
                        s.cancelReason
                      ),
                  },
                ]
              : []),
          ]}
        />
      )}
      <Modal open={creating} title={t('daySwaps.new')} okText={tc('action.save')} onCancel={() => setCreating(false)} onOk={() => form.submit()} destroyOnHidden>
        <Form<SwapForm>
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            try {
              await act.create.mutateAsync({
                legalEntityId: legalEntityId!,
                locationId: v.locationId ?? null,
                employeeCategoryCode: v.employeeCategoryCode || null,
                offDate: v.offDate.format(ISO_DATE),
                workDate: v.workDate.format(ISO_DATE),
                nameVi: v.nameVi,
                nameEn: v.nameEn || null,
                reasonText: v.reasonText,
                legalRef: v.legalRef || null,
              });
              fb.created();
              setCreating(false);
              form.resetFields();
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="offDate" label={t('daySwaps.offDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} aria-label={t('daySwaps.offDate')} />
          </Form.Item>
          <Form.Item name="workDate" label={t('daySwaps.workDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} aria-label={t('daySwaps.workDate')} />
          </Form.Item>
          <Form.Item name="nameVi" label={tc('field.nameVi')} rules={[{ required: true, max: 200 }]}>
            <Input aria-label={tc('field.nameVi')} />
          </Form.Item>
          <Form.Item name="nameEn" label={tc('field.nameEn')} rules={[{ max: 200 }]}>
            <Input aria-label={tc('field.nameEn')} />
          </Form.Item>
          <Form.Item name="locationId" label={tc('field.location')}>
            <LocationSelect aria-label={tc('field.location')} legalEntityId={legalEntityId} />
          </Form.Item>
          <Form.Item name="employeeCategoryCode" label={t('daySwaps.category')} rules={[{ max: 40 }]}>
            <Input aria-label={t('daySwaps.category')} />
          </Form.Item>
          <Form.Item name="reasonText" label={tc('field.reason')} rules={[{ required: true, max: 1000 }]}>
            <Input.TextArea aria-label={tc('field.reason')} rows={2} />
          </Form.Item>
          <Form.Item name="legalRef" label={t('daySwaps.legalRef')} rules={[{ max: 200 }]}>
            <Input aria-label={t('daySwaps.legalRef')} />
          </Form.Item>
        </Form>
      </Modal>
      <Modal open={!!cancelling} title={t('daySwaps.cancel')} okText={tc('action.confirm')} okButtonProps={{ danger: true }} onCancel={() => setCancelling(null)} onOk={() => cancelForm.submit()} destroyOnHidden>
        <Form<{ reason: string }>
          form={cancelForm}
          layout="vertical"
          onFinish={async ({ reason }) => {
            if (!cancelling) return;
            try {
              await act.cancel.mutateAsync({ id: cancelling.id, reason, version: cancelling.version });
              setCancelling(null);
              fb.done(t('daySwaps.cancelled'));
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="reason" label={tc('field.reason')} rules={[{ required: true, max: 1000 }]}>
            <Input.TextArea aria-label={tc('field.reason')} rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
