import { useState } from 'react';
import { Button, DatePicker, Form, Input, Select, Space } from 'antd';
import { DownloadOutlined, PlusOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { saveBlob } from '@/shared/api';
import { DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import { RELEASE_STATUSES, masterDataApi, type ReleaseView } from './api';
import { useCreateRelease, useReleases, useUpdateRelease } from './queries';

/** Global master-data releases: administrative units, banks, countries (BR-SAAS-032, US-SAAS-014/015). */
export function MasterDataPage() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const navigate = useNavigate();
  const feedback = useFeedback();
  const [status, setStatus] = useState<string | undefined>();
  const q = useReleases(status);
  const [open, setOpen] = useState(false);
  const downloadTemplate = async () => {
    try {
      const { blob, fileName } = await masterDataApi.template();
      saveBlob(blob, fileName ?? 'master-data-release.xlsx');
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <div>
      <PageHeader
        title={t('md.title')}
        subTitle={t('md.subTitle')}
        extra={
          <>
            <Button icon={<DownloadOutlined />} onClick={() => void downloadTemplate()}>
              {t('md.template')}
            </Button>
            <RoleGate anyOf={R.MASTER_DATA_AUTHOR}>
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
                {t('md.new')}
              </Button>
            </RoleGate>
          </>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('common.status')}
          placeholder={t('common.status')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={RELEASE_STATUSES.map((s) => ({ value: s, label: labels[s] ?? s }))}
        />
      </Space>
      <DataTable<ReleaseView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(r) => ({ onClick: () => void navigate({ to: '/platform/master-data/$releaseId', params: { releaseId: r.id } }), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('md.releaseNo'), dataIndex: 'releaseNo', render: (n?: number | null) => (n ? `#${n}` : '—') },
          { title: t('md.releaseTitle'), dataIndex: 'title' },
          { title: t('md.effectiveDate'), dataIndex: 'effectiveDate', render: (d: string) => formatDate(d) },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={labels} /> },
          { title: t('md.author'), dataIndex: 'createdByName', render: (n?: string | null) => n ?? '—' },
          { title: t('md.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDateTime(d) },
          { title: t('legal.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => (d ? formatDateTime(d) : '—') },
        ]}
      />
      {open ? <ReleaseDrawer onClose={() => setOpen(false)} onSaved={(r) => void navigate({ to: '/platform/master-data/$releaseId', params: { releaseId: r.id } })} /> : null}
    </div>
  );
}

interface ReleaseForm {
  title: string;
  effectiveDate: Dayjs;
  noticeVi?: string;
  noticeEn?: string;
}

/** Create a release (empty datasets, filled by the Excel upload) or edit its header and notices. */
export function ReleaseDrawer({ release, onClose, onSaved }: { release?: ReleaseView; onClose: () => void; onSaved?: (r: ReleaseView) => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<ReleaseForm>();
  const create = useCreateRelease();
  const update = useUpdateRelease(release?.id ?? '');
  const mutation = release ? update : create;
  const feedback = useFeedback();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const r = await mutation.mutateAsync({
        title: v.title,
        effectiveDate: v.effectiveDate.format(ISO_DATE),
        noticeVi: v.noticeVi || null,
        noticeEn: v.noticeEn || null,
        content: null,
      });
      feedback.saved();
      onClose();
      onSaved?.(r);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={release ? t('md.edit') : t('md.new')} onSubmit={() => void submit()} submitting={mutation.isPending} error={mutation.error}>
      <Form
        form={form}
        layout="vertical"
        initialValues={
          release
            ? { title: release.title, effectiveDate: dayjs(release.effectiveDate), noticeVi: release.noticeVi ?? '', noticeEn: release.noticeEn ?? '' }
            : undefined
        }
      >
        <Form.Item name="title" label={t('md.releaseTitle')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="effectiveDate" label={t('md.effectiveDate')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} />
        </Form.Item>
        <Form.Item name="noticeVi" label={t('md.noticeVi')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="noticeEn" label={t('md.noticeEn')}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
