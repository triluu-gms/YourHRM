import { Button, List, Space, Tag, Typography } from 'antd';
import { DownloadOutlined, PaperClipOutlined } from '@ant-design/icons';
import { useMutation, useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http, type ISOInstant, type UUID } from '@/shared/api';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { formatNumber } from '@/shared/format';
import { ATT_NS } from './i18n';

/** `AttachmentFiles.FileView`: a file a T&A request cites. */
export interface RequestFile {
  id: UUID;
  title?: string | null;
  fileName?: string | null;
  mediaType?: string | null;
  sizeBytes?: number | null;
  status: string;
  scanStatus?: string | null;
  uploadedAt?: ISOInstant | null;
  downloadable: boolean;
}

interface DownloadLink {
  url: string;
  expiresAt: ISOInstant;
  fileName: string;
}

/** Where the files of one request are read: leave requests (ATT-061) and attendance corrections (BR-ATT-036). */
export type RequestFilesOf = { kind: 'leave'; requestId: UUID } | { kind: 'correction'; correctionId: UUID };

const base = (of: RequestFilesOf) =>
  of.kind === 'leave'
    ? `/attendance/leave-requests/${of.requestId}/attachments`
    : `/attendance/timesheet-corrections/${of.correctionId}/attachments`;

export const requestFilesApi = {
  list: (of: RequestFilesOf) => http.get<RequestFile[]>(base(of)),
  link: (of: RequestFilesOf, documentId: UUID) => http.post<DownloadLink>(`${base(of)}/${documentId}/download-link`),
};

const size = (bytes?: number | null) =>
  bytes == null
    ? ''
    : bytes < 1024 * 1024
      ? `${formatNumber(Math.ceil(bytes / 1024))} KB`
      : `${formatNumber(Math.round((bytes / 1048576) * 10) / 10)} MB`;

/**
 * The supporting files a T&A request cites, opened through T&A, which checks the caller's data scope on the request and
 * audits each download: the line manager approving a leave request (`att.leave_request.view_attachment`, ATT-061),
 * HR / payroll viewing a correction (`att.timesheet.view`, BR-ATT-036). A file still being virus-scanned is listed
 * but cannot be opened yet.
 */
export function RequestFiles({ of, enabled = true }: { of: RequestFilesOf; enabled?: boolean }) {
  const { t } = useTranslation(ATT_NS);
  const fb = useFeedback();
  const q = useQuery({ queryKey: ['att', 'request-files', of], queryFn: () => requestFilesApi.list(of), enabled });
  const open = useMutation({
    mutationFn: (documentId: UUID) => requestFilesApi.link(of, documentId),
    onSuccess: (l) => {
      window.open(l.url, '_blank', 'noopener');
    },
    onError: (e) => fb.failed(e),
  });
  if (q.error) return <ProblemAlert error={q.error} />;
  return (
    <List<RequestFile>
      size="small"
      loading={q.isLoading}
      dataSource={q.data ?? []}
      locale={{ emptyText: t('files.none') }}
      renderItem={(f) => (
        <List.Item
          actions={[
            <Button
              key="open"
              size="small"
              icon={<DownloadOutlined />}
              disabled={!f.downloadable}
              loading={open.isPending && open.variables === f.id}
              aria-label={t('files.open', { name: f.title ?? f.fileName ?? f.id })}
              onClick={() => open.mutate(f.id)}
            >
              {t('files.openShort')}
            </Button>,
          ]}
        >
          <Space size={6} wrap>
            <PaperClipOutlined />
            <Typography.Text>{f.title ?? f.fileName ?? f.id}</Typography.Text>
            <Typography.Text type="secondary">{size(f.sizeBytes)}</Typography.Text>
            {!f.downloadable ? <Tag>{t('files.scanning')}</Tag> : null}
          </Space>
        </List.Item>
      )}
    />
  );
}
