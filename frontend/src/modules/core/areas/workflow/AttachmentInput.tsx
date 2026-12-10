import { useState } from 'react';
import { Button, List, Space, Tag, Typography, Upload } from 'antd';
import { DeleteOutlined, PaperClipOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { useFeedback } from '@/shared/components';
import { formatBytes } from '../documents/api';
import '../documents/i18n';
import { MAX_ATTACHMENTS, type DocumentView } from './api';
import { useUploadAttachment } from './queries';
import './i18n';

/** What the document service accepts by default (`DocumentService.DEFAULT_MEDIA_TYPES`); the server has the last word. */
export const ATTACHMENT_ACCEPT = '.pdf,.docx,.xlsx,.png,.jpg,.jpeg,.csv';

/**
 * Files cited by an approval action or comment (BR-CORE-054). Each file is uploaded to the request at once
 * (`POST /core/workflow/instances/{id}/attachments`, where the tenant's size and type limits apply and the file is
 * queued for the antivirus scan); the action then sends the document ids. Removing a file here only stops citing it.
 */
export function AttachmentInput({
  instanceId,
  value = [],
  onChange,
  disabled,
}: {
  instanceId: UUID | undefined;
  value?: DocumentView[];
  onChange?: (docs: DocumentView[]) => void;
  disabled?: boolean;
}) {
  const { t } = useTranslation('core-workflow');
  const fb = useFeedback();
  const upload = useUploadAttachment(instanceId);
  const [pending, setPending] = useState(0);
  const full = value.length + pending >= MAX_ATTACHMENTS;

  const add = async (file: File) => {
    if (!instanceId || full) return;
    setPending((n) => n + 1);
    try {
      const doc = await upload.mutateAsync(file);
      onChange?.([...value, doc]);
    } catch (e) {
      fb.failed(e);
    } finally {
      setPending((n) => n - 1);
    }
  };

  return (
    <Space direction="vertical" style={{ width: '100%' }} size={4}>
      <Upload
        accept={ATTACHMENT_ACCEPT}
        multiple={false}
        showUploadList={false}
        disabled={disabled || full || !instanceId}
        beforeUpload={(file) => {
          void add(file as File);
          return false;
        }}
      >
        <Button icon={<UploadOutlined />} loading={pending > 0} disabled={disabled || full || !instanceId}>
          {t('attachments.add')}
        </Button>
      </Upload>
      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
        {t('attachments.hint', { max: MAX_ATTACHMENTS })}
      </Typography.Text>
      {value.length > 0 ? (
        <List
          size="small"
          dataSource={value}
          renderItem={(d) => {
            const v = d.versions.at(-1);
            return (
              <List.Item
                actions={[
                  <Button
                    key="remove"
                    size="small"
                    type="text"
                    icon={<DeleteOutlined />}
                    aria-label={t('attachments.remove', { name: v?.fileName ?? d.title })}
                    onClick={() => onChange?.(value.filter((x) => x.id !== d.id))}
                  />,
                ]}
              >
                <Space size={6}>
                  <PaperClipOutlined />
                  <span>{v?.fileName ?? d.title}</span>
                  {v ? <Typography.Text type="secondary">{formatBytes(v.sizeBytes)}</Typography.Text> : null}
                  {d.status === 'PENDING_SCAN' ? <Tag color="processing">{t('attachments.scanning')}</Tag> : null}
                </Space>
              </List.Item>
            );
          }}
        />
      ) : null}
    </Space>
  );
}
