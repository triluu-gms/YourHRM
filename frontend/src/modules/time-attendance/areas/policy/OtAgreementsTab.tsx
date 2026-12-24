import { useEffect, useState } from 'react';
import { Alert, Button, DatePicker, Empty, Form, Input, Modal, Space, Typography, Upload } from 'antd';
import { PaperClipOutlined, UploadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { LegalEntitySelect } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import { policyApi, type OtAgreementRow } from './api';
import { useCreateOtAgreement, useEndOtAgreement, useOtAgreements } from './queries';
import { POLICY_NS as NS } from './i18n';

const ACCEPT = '.pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png';

/**
 * Dev3 ta-p2-r2 (D-ta-dev3-04): the collective overtime agreements of a legal entity, the condition of the AUTO
 * overtime detection mode (BLLĐ 2019 Art. 107(2)): reference, signed file (Core document), dates in force.
 */
export function OtAgreementsTab() {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [adding, setAdding] = useState(false);
  const [ending, setEnding] = useState<OtAgreementRow | null>(null);
  const q = useOtAgreements(legalEntityId);
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <Alert type="info" showIcon message={t('agreement.hint')} />
      <Space wrap>
        <LegalEntitySelect
          aria-label={t('field.legalEntity')}
          placeholder={t('agreement.chooseLe')}
          style={{ minWidth: 320 }}
          value={legalEntityId}
          onChange={(v: UUID | undefined) => setLegalEntityId(v ?? undefined)}
        />
        <PermissionGate anyOf={P.POLICY_UPDATE}>
          <Button type="primary" disabled={!legalEntityId} onClick={() => setAdding(true)}>
            {t('agreement.add')}
          </Button>
        </PermissionGate>
      </Space>
      {!legalEntityId ? (
        <Empty description={t('agreement.chooseLe')} />
      ) : (
        <DataTable<OtAgreementRow>
          data={q.data}
          isLoading={q.isLoading}
          error={q.error}
          locale={{ emptyText: t('agreement.empty') }}
          columns={[
            { title: t('agreement.referenceNo'), dataIndex: 'referenceNo', key: 'ref' },
            { title: t('field.validFrom'), key: 'from', render: (_, r) => formatDate(r.validFrom) },
            { title: t('field.validTo'), key: 'to', render: (_, r) => (r.validTo ? formatDate(r.validTo) : t('openEnded')) },
            { title: t('field.note'), dataIndex: 'note', key: 'note' },
            {
              title: tc('field.actions'),
              key: 'actions',
              render: (_, r) =>
                r.validTo ? null : (
                  <PermissionGate anyOf={P.POLICY_UPDATE}>
                    <Button size="small" onClick={() => setEnding(r)}>
                      {t('end')}
                    </Button>
                  </PermissionGate>
                ),
            },
          ]}
        />
      )}
      <AgreementDrawer open={adding} legalEntityId={legalEntityId} onClose={() => setAdding(false)} />
      <EndAgreementModal key={ending?.id ?? 'none'} row={ending} onClose={() => setEnding(null)} />
    </Space>
  );
}

interface AgreementForm {
  referenceNo: string;
  documentId: UUID;
  validFrom: Dayjs;
  validTo?: Dayjs | null;
  note?: string;
}

function AgreementDrawer({ open, legalEntityId, onClose }: { open: boolean; legalEntityId?: UUID; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AgreementForm>();
  const create = useCreateOtAgreement();

  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue({ validFrom: dayjs() });
    }
  }, [open, form]);

  const submit = async () => {
    if (!legalEntityId) return;
    let v: AgreementForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        legalEntityId,
        body: {
          referenceNo: v.referenceNo,
          documentId: v.documentId,
          validFrom: v.validFrom.format(ISO_DATE),
          validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
          note: v.note || null,
        },
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer's problem alert
    }
  };

  const required = { required: true, message: t('required') };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('agreement.add')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical">
        <Form.Item name="referenceNo" label={t('agreement.referenceNo')} rules={[required]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="documentId" label={t('agreement.file')} rules={[{ required: true, message: t('agreement.fileRequired') }]}>
          <AgreementFileField key={open ? 'open' : 'closed'} legalEntityId={legalEntityId} />
        </Form.Item>
        <Form.Item name="validFrom" label={t('field.validFrom')} rules={[required]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="validTo" label={t('field.validTo')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')}>
          <Input.TextArea rows={2} maxLength={1000} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** Uploads the signed file to Core at once; the form value is its document id. */
function AgreementFileField({
  legalEntityId,
  onChange,
}: {
  legalEntityId?: UUID;
  value?: UUID;
  onChange?: (id: UUID) => void;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [uploading, setUploading] = useState(false);
  const [fileName, setFileName] = useState<string | null>(null);
  const upload = async (file: File) => {
    if (!legalEntityId) return;
    setUploading(true);
    try {
      const doc = await policyApi.uploadAgreement(legalEntityId, file);
      setFileName(doc.title ?? file.name);
      onChange?.(doc.id);
      fb.done(t('agreement.uploaded'));
    } catch (e) {
      fb.failed(e);
    } finally {
      setUploading(false);
    }
  };
  return (
    <Space>
      <Upload
        accept={ACCEPT}
        showUploadList={false}
        maxCount={1}
        beforeUpload={(file) => {
          void upload(file as File);
          return false;
        }}
      >
        <Button icon={<UploadOutlined />} loading={uploading}>
          {t('agreement.upload')}
        </Button>
      </Upload>
      {fileName ? (
        <Typography.Text>
          <PaperClipOutlined /> {fileName}
        </Typography.Text>
      ) : null}
    </Space>
  );
}

function EndAgreementModal({ row, onClose }: { row: OtAgreementRow | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const end = useEndOtAgreement();
  const [date, setDate] = useState<Dayjs | null>(dayjs().add(1, 'day'));
  const submit = async () => {
    if (!row || !date) return;
    try {
      await end.mutateAsync({ id: row.id, validTo: date.format(ISO_DATE), version: row.version });
      fb.saved();
      onClose();
    } catch {
      // shown below
    }
  };
  return (
    <Modal open={!!row} title={t('agreement.endTitle')} onCancel={onClose} onOk={() => void submit()} confirmLoading={end.isPending}>
      {end.error ? <ProblemAlert error={end.error} style={{ marginBottom: 12 }} /> : null}
      <Form layout="vertical">
        <Form.Item label={t('field.endDate')}>
          <DatePicker format={DATE_FORMAT} value={date} onChange={setDate} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
