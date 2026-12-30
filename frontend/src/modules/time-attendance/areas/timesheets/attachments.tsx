import { Button, List, Space, Typography, Upload } from 'antd';
import { DeleteOutlined, PaperClipOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { formatNumber } from '@/shared/format';
import { TIMESHEETS_NS } from './i18n';

/**
 * Files attached to a correction request (BR-ATT-036). Each file is stored twice, for two readers:
 * - first as correction evidence of the employment (`POST /core/documents`, type `ATT_CORRECTION_EVIDENCE`), cited by
 *   the request in `attachmentDocumentIds`, so they stay on the correction for HR and payroll;
 * - then on the request's Core workflow instance, like the files of Core's TaskActionDrawer (BR-CORE-054): uploaded
 *   once the request exists (`POST /core/workflow/instances/{id}/attachments`) and cited by the requester in one
 *   comment, so the approver sees them on the request and in the trail.
 * The tenant's size / type limits and the antivirus scan apply to both.
 */

/** What Core's document service accepts by default (`DocumentService.DEFAULT_MEDIA_TYPES`); the server decides. */
export const ATTACHMENT_ACCEPT = '.pdf,.docx,.xlsx,.png,.jpg,.jpeg,.csv';
/** At most this many files per workflow action (`WorkflowEngine.MAX_ATTACHMENTS`). */
export const MAX_ATTACHMENTS = 10;

const WF = '/core/workflow/instances';

/** Core's document type of correction evidence (`CorrectionDocuments.EVIDENCE`), owned by the employment. */
export const CORRECTION_EVIDENCE_TYPE = 'ATT_CORRECTION_EVIDENCE';

export const requestFilesApi = {
  /** Uploads one file as correction evidence of `employmentId`. */
  evidence: (employmentId: UUID, file: File) => {
    const form = new FormData();
    form.append('file', file);
    form.append('documentTypeCode', CORRECTION_EVIDENCE_TYPE);
    form.append('ownerEntityId', employmentId);
    form.append('title', file.name);
    return http.post<{ id: UUID }>('/core/documents', form);
  },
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

export interface EvidenceOutcome {
  /** Document ids the request cites in `attachmentDocumentIds`. */
  ids: UUID[];
  /** The files accepted (also attached to the workflow request afterwards). */
  accepted: File[];
  /** File names Core refused (type, size, content). */
  failed: string[];
}

/** Uploads the files as correction evidence of the employment, before the request is created. Never throws. */
export async function uploadCorrectionEvidence(employmentId: UUID | undefined, files: File[]): Promise<EvidenceOutcome> {
  const out: EvidenceOutcome = { ids: [], accepted: [], failed: [] };
  if (!employmentId) return { ...out, failed: files.map((f) => f.name) };
  for (const f of files.slice(0, MAX_ATTACHMENTS)) {
    try {
      out.ids.push((await requestFilesApi.evidence(employmentId, f)).id);
      out.accepted.push(f);
    } catch {
      out.failed.push(f.name);
    }
  }
  return out;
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
