import { useState } from 'react';
import { Button, List, Space, Tag, Typography, Upload } from 'antd';
import { DeleteOutlined, PaperClipOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { useFeedback } from '@/shared/components';
import { NS } from './components';

/** Core's document type of leave evidence (`LeaveDocuments.EVIDENCE`): owned by the employment until cited. */
export const LEAVE_EVIDENCE_TYPE = 'ATT_LEAVE_EVIDENCE';
export const LEAVE_EVIDENCE_ACCEPT = '.pdf,.jpg,.jpeg,.png,application/pdf,image/jpeg,image/png';
const MAX_FILES = 10;

/** `core.api.Documents.DocumentView` (the fields shown here). */
interface UploadedDocument {
  id: UUID;
  title?: string | null;
  status: string;
}

/** Uploads one file to Core's document service as leave evidence of `employmentId` (BR-ATT-062/063). */
export function uploadLeaveEvidence(employmentId: UUID, file: File): Promise<UploadedDocument> {
  const form = new FormData();
  form.append('file', file);
  form.append('documentTypeCode', LEAVE_EVIDENCE_TYPE);
  form.append('ownerEntityId', employmentId);
  form.append('title', file.name);
  return http.post<UploadedDocument>('/core/documents', form);
}

/**
 * Form control of a leave request's supporting documents (medical certificate, birth certificate …): each chosen
 * file is uploaded at once to Core (antivirus scan there) and its document id becomes part of the value, which the
 * request cites in `attachmentDocumentIds`. Used by the HR drawer and the employee's ESS drawer.
 */
export function LeaveAttachmentsField({
  employmentId,
  value,
  onChange,
  disabled,
}: {
  employmentId: UUID | undefined;
  value?: UUID[];
  onChange?: (ids: UUID[]) => void;
  disabled?: boolean;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [uploading, setUploading] = useState(false);
  const [docs, setDocs] = useState<Record<UUID, UploadedDocument>>({});
  const ids = value ?? [];

  const add = async (file: File) => {
    if (!employmentId) return;
    setUploading(true);
    try {
      const doc = await uploadLeaveEvidence(employmentId, file);
      setDocs((d) => ({ ...d, [doc.id]: doc }));
      onChange?.([...ids, doc.id]);
      fb.done(t('attach.uploaded'));
    } catch (e) {
      fb.failed(e);
    } finally {
      setUploading(false);
    }
  };

  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <Upload
        accept={LEAVE_EVIDENCE_ACCEPT}
        showUploadList={false}
        maxCount={1}
        disabled={disabled || !employmentId || ids.length >= MAX_FILES}
        beforeUpload={(file) => {
          void add(file as File);
          return false;
        }}
      >
        <Button icon={<UploadOutlined />} loading={uploading} disabled={disabled || !employmentId || ids.length >= MAX_FILES}>
          {t('attach.upload')}
        </Button>
      </Upload>
      {ids.length ? (
        <List
          size="small"
          bordered
          dataSource={ids}
          renderItem={(id) => {
            const d = docs[id];
            return (
              <List.Item
                actions={[
                  <Button
                    key="remove"
                    type="text"
                    size="small"
                    danger
                    disabled={disabled}
                    icon={<DeleteOutlined />}
                    aria-label={t('attach.remove')}
                    onClick={() => onChange?.(ids.filter((x) => x !== id))}
                  />,
                ]}
              >
                <Space>
                  <PaperClipOutlined />
                  <Typography.Text>{d?.title ?? id}</Typography.Text>
                  {d?.status === 'PENDING_SCAN' ? <Tag>{t('attach.scanning')}</Tag> : null}
                </Space>
              </List.Item>
            );
          }}
        />
      ) : null}
    </Space>
  );
}
