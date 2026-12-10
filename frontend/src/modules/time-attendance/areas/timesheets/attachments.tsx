import { Button, List, Space, Typography, Upload } from 'antd';
import { DeleteOutlined, PaperClipOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { formatNumber } from '@/shared/format';
import { TIMESHEETS_NS } from './i18n';

/**
 * Files attached to a correction request (BR-ATT-036). They live on the request's Core workflow instance, like the
 * files of Core's TaskActionDrawer (BR-CORE-054): the request is created first, then each file is uploaded to the
 * instance (`POST /core/workflow/instances/{id}/attachments`, where the tenant's size / type limits and the antivirus
 * scan apply) and the requester cites them in one comment, so the approver sees them on the request and in the trail.
 */

/** What Core's document service accepts by default (`DocumentService.DEFAULT_MEDIA_TYPES`); the server decides. */
export const ATTACHMENT_ACCEPT = '.pdf,.docx,.xlsx,.png,.jpg,.jpeg,.csv';
/** At most this many files per workflow action (`WorkflowEngine.MAX_ATTACHMENTS`). */
export const MAX_ATTACHMENTS = 10;

const WF = '/core/workflow/instances';

export const requestFilesApi = {
  upload: (instanceId: UUID, file: File) => {
    const form = new FormData();
    form.append('file', file);
    return http.post<{ id: UUID }>(`${WF}/${instanceId}/attachments`, form);
  },
  /** Requester comment citing uploaded files (`InstanceActionRequest`). */
  cite: (instanceId: UUID, attachmentIds: UUID[], comment: string) =>
    http.post<void>(`${WF}/${instanceId}/actions`, { action: 'COMMENT', comment, attachmentIds }),
};

export interface AttachOutcome {
  attached: number;
  /** File names that could not be uploaded (type, size or scan refused) or cited. */
  failed: string[];
}

/** Uploads the files to the request and cites the ones accepted in one comment. Never throws. */
export async function attachToRequest(instanceId: UUID, files: File[], comment: string): Promise<AttachOutcome> {
  const ids: UUID[] = [];
  const failed: string[] = [];
  for (const f of files.slice(0, MAX_ATTACHMENTS)) {
    try {
      ids.push((await requestFilesApi.upload(instanceId, f)).id);
    } catch {
      failed.push(f.name);
    }
  }
  if (ids.length > 0) {
    try {
      await requestFilesApi.cite(instanceId, ids, comment);
    } catch {
      return { attached: 0, failed: files.map((f) => f.name) };
    }
  }
  return { attached: ids.length, failed };
}

const size = (bytes: number) =>
  bytes < 1024 * 1024 ? `${formatNumber(Math.ceil(bytes / 1024))} KB` : `${formatNumber(Math.round((bytes / 1048576) * 10) / 10)} MB`;

/** Form control: files picked locally, uploaded after the request is created ({@link attachToRequest}). */
export function RequestFilesInput({
  value = [],
  onChange,
  disabled,
}: {
  value?: File[];
  onChange?: (files: File[]) => void;
  disabled?: boolean;
}) {
  const { t } = useTranslation(TIMESHEETS_NS);
  const full = value.length >= MAX_ATTACHMENTS;
  return (
    <Space direction="vertical" style={{ width: '100%' }} size={4}>
      <Upload
        accept={ATTACHMENT_ACCEPT}
        multiple
        showUploadList={false}
        disabled={disabled || full}
        beforeUpload={(file) => {
          onChange?.([...value, file as File].slice(0, MAX_ATTACHMENTS));
          return false;
        }}
      >
        <Button icon={<UploadOutlined />} disabled={disabled || full}>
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
          renderItem={(f, i) => (
            <List.Item
              actions={[
                <Button
                  key="remove"
                  size="small"
                  type="text"
                  icon={<DeleteOutlined />}
                  aria-label={t('attachments.remove', { name: f.name })}
                  onClick={() => onChange?.(value.filter((_, j) => j !== i))}
                />,
              ]}
            >
              <Space size={6}>
                <PaperClipOutlined />
                <span>{f.name}</span>
                <Typography.Text type="secondary">{size(f.size)}</Typography.Text>
              </Space>
            </List.Item>
          )}
        />
      ) : null}
    </Space>
  );
}
