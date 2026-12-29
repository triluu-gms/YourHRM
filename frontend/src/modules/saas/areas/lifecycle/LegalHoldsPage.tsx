import { useState } from 'react';
import { Button, Form, Input, Modal, Select, Space, Switch, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { useRetentionRegister } from '../privacy/queries';
import { PersonSelect, UserName } from '../privacy/components';
import { PRIVACY_NS } from '../privacy/i18n';
import type { HoldRequest, LegalHold } from './api';
import { useHolds, usePlaceHold, useReleaseHold } from './queries';
import { LIFECYCLE_NS } from './i18n';

/**
 * Legal holds of the tenant (BR-SAAS-082): the DPO places a hold on a data category or a data subject, which the
 * retention job then skips; a tenant-wide hold (which stops the purge) is the vendor's and only shown here.
 */
export function LegalHoldsPage() {
  const { t } = useTranslation(LIFECYCLE_NS);
  const { t: tp } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [activeOnly, setActiveOnly] = useState(true);
  const [placing, setPlacing] = useState(false);
  const [releasing, setReleasing] = useState<LegalHold | null>(null);
  const q = useHolds(activeOnly);
  const release = useReleaseHold();
  const [form] = Form.useForm<{ reason: string }>();

  const doRelease = async () => {
    if (!releasing) return;
    const v = await form.validateFields();
    try {
      await release.mutateAsync({ id: releasing.id, reason: v.reason.trim() });
      feedback.done(t('holds.released'));
      setReleasing(null);
    } catch {
      // shown in the modal
    }
  };

  return (
    <div>
      <PageHeader
        title={t('holds.title')}
        subTitle={t('holds.subTitle')}
        extra={
          <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
            <Button type="primary" onClick={() => setPlacing(true)}>
              {t('holds.new')}
            </Button>
          </PermissionGate>
        }
      />
      <Space style={{ marginBottom: 12 }}>
        <Switch checked={activeOnly} onChange={setActiveOnly} aria-label={t('holds.activeOnly')} />
        {t('holds.activeOnly')}
      </Space>
      <DataTable<LegalHold>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('holds.scope'), dataIndex: 'scope', render: (s: string) => <Tag color={s === 'TENANT' ? 'red' : 'blue'}>{t(`holdScope.${s}`, { defaultValue: s })}</Tag> },
          {
            title: t('holds.category') + ' / ' + t('holds.subject'),
            key: 'target',
            render: (_, h) =>
              h.dataCategory ? tp(`dataCategory.${h.dataCategory}`, { defaultValue: h.dataCategory }) : h.subjectId ? `${tp(`subjectType.${h.subjectType}`, { defaultValue: h.subjectType ?? '' })} ${h.subjectId.slice(-8)}` : '—',
          },
          { title: t('holds.reason'), dataIndex: 'reason' },
          { title: t('holds.reference'), dataIndex: 'reference', render: (v?: string | null) => v ?? '—' },
          { title: t('holds.placedAt'), dataIndex: 'placedAt', render: (v: string) => formatDateTime(v) },
          {
            title: t('holds.placedBy'),
            key: 'by',
            render: (_, h) => (h.placedByType === 'OPERATOR' ? t('holds.vendor') : <UserName id={h.placedBy} />),
          },
          {
            title: t('holds.releasedAt'),
            dataIndex: 'releasedAt',
            render: (v: string | null | undefined, h) => (v ? `${formatDateTime(v)} – ${h.releaseReason ?? ''}` : <Tag color="green">{t('holds.active')}</Tag>),
          },
          {
            key: 'actions',
            render: (_, h) =>
              !h.releasedAt && h.scope !== 'TENANT' ? (
                <PermissionGate anyOf={P.LEGAL_HOLD_UPDATE}>
                  <Button size="small" onClick={() => setReleasing(h)}>
                    {t('holds.release')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {placing ? <PlaceHoldDrawer onClose={() => setPlacing(false)} /> : null}
      <Modal
        open={!!releasing}
        title={t('holds.releaseTitle')}
        onCancel={() => {
          setReleasing(null);
          release.reset();
        }}
        onOk={() => void doRelease()}
        okText={t('holds.release')}
        confirmLoading={release.isPending}
        destroyOnHidden
      >
        {release.error ? <ProblemAlert error={release.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical" preserve={false}>
          <Form.Item name="reason" label={t('holds.releaseReason')} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}

function PlaceHoldDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(LIFECYCLE_NS);
  const { t: tp } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const place = usePlaceHold();
  const register = useRetentionRegister();
  const [form] = Form.useForm<HoldRequest>();
  const scope = Form.useWatch('scope', form);
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await place.mutateAsync({
        scope: v.scope,
        dataCategory: v.scope === 'CATEGORY' ? v.dataCategory : null,
        subjectType: v.scope === 'SUBJECT' ? 'PERSON' : null,
        subjectId: v.scope === 'SUBJECT' ? v.subjectId : null,
        reason: v.reason.trim(),
        reference: v.reference?.trim() || null,
      });
      feedback.done(t('holds.placed'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('holds.new')} onSubmit={() => void submit()} submitting={place.isPending} error={place.error} submitLabel={t('holds.new')}>
      <Form form={form} layout="vertical" initialValues={{ scope: 'CATEGORY' }}>
        <Form.Item name="scope" label={t('holds.scope')} rules={[{ required: true }]}>
          <Select
            options={(['CATEGORY', 'SUBJECT'] as const).map((s) => ({ value: s, label: t(`holdScope.${s}`) }))}
          />
        </Form.Item>
        {scope === 'SUBJECT' ? (
          <Form.Item name="subjectId" label={t('holds.subject')} rules={[{ required: true }]}>
            <PersonSelect />
          </Form.Item>
        ) : (
          <Form.Item name="dataCategory" label={t('holds.category')} rules={[{ required: true }]}>
            <Select
              loading={register.isLoading}
              options={(register.data ?? []).map((r) => ({ value: r.dataCategory, label: tp(`dataCategory.${r.dataCategory}`, { defaultValue: r.dataCategory }) }))}
            />
          </Form.Item>
        )}
        <Form.Item name="reason" label={t('holds.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
        <Form.Item name="reference" label={t('holds.reference')}>
          <Input maxLength={200} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
