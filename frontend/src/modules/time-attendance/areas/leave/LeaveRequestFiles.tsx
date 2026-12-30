import { Button, List, Space, Tag, Typography } from 'antd';
import { DownloadOutlined, PaperClipOutlined } from '@ant-design/icons';
import { useMutation, useQueries } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { useFeedback } from '@/shared/components';
import { ATT_NS, RequestFiles } from '../../common';
import { AttendancePermissions as P } from '../../permissions';

/**
 * The files a leave request cites (ATT-061). With `att.leave_request.view_attachment` (the line manager through Core's
 * derived role, HR admins) they are read through T&A, which checks the data scope on the request and audits every
 * download. A role holding only `att.leave_request.view` opens them through Core's document service, which checks
 * that permission on the employment itself.
 */
export function LeaveRequestFiles({ requestId, documentIds }: { requestId: UUID; documentIds?: UUID[] | null }) {
  const viaAttendance = usePermission(P.LEAVE_REQUEST_VIEW_ATTACHMENT);
  if (viaAttendance) return <RequestFiles of={{ kind: 'leave', requestId }} />;
  return <CoreDocumentFiles ids={documentIds ?? []} />;
}

interface CoreDocument {
  id: UUID;
  title?: string | null;
  status: string;
  currentVersionNo: number;
  versions?: { versionNo: number; fileName: string; scanStatus: string }[];
}

function CoreDocumentFiles({ ids }: { ids: UUID[] }) {
  const { t } = useTranslation(ATT_NS);
  const fb = useFeedback();
  const docs = useQueries({
    queries: ids.map((id) => ({ queryKey: ['core', 'document', id], queryFn: () => http.get<CoreDocument>(`/core/documents/${id}`) })),
  });
  const open = useMutation({
    mutationFn: (id: UUID) => http.post<{ url: string }>(`/core/documents/${id}/download-link`),
    onSuccess: (l) => {
      window.open(l.url, '_blank', 'noopener');
    },
    onError: (e) => fb.failed(e),
  });
  if (ids.length === 0) return <Typography.Text type="secondary">{t('files.none')}</Typography.Text>;
  return (
    <List
      size="small"
      dataSource={ids.map((id, i) => ({ id, doc: docs[i]?.data }))}
      renderItem={({ id, doc }) => {
        const v = doc?.versions?.find((x) => x.versionNo === doc.currentVersionNo);
        const ready = doc?.status === 'ACTIVE' && (v?.scanStatus === 'CLEAN' || v?.scanStatus === 'SKIPPED');
        const name = doc?.title ?? v?.fileName ?? id;
        return (
          <List.Item
            actions={[
              <Button
                key="open"
                size="small"
                icon={<DownloadOutlined />}
                disabled={!ready}
                aria-label={t('files.open', { name })}
                onClick={() => open.mutate(id)}
              >
                {t('files.openShort')}
              </Button>,
            ]}
          >
            <Space size={6}>
              <PaperClipOutlined />
              <Typography.Text>{name}</Typography.Text>
              {doc && !ready ? <Tag>{t('files.scanning')}</Tag> : null}
            </Space>
          </List.Item>
        );
      }}
    />
  );
}

/**
 * Core's approval screens (task drawer, request detail) for an `att.leave_request` subject: the request's files for
 * the line manager approving it (ATT-061), and a link to the request for HR.
 */
export function LeaveWorkflowPanel({ subjectId }: { subjectId: string }) {
  const { t } = useTranslation(ATT_NS);
  const canFiles = usePermission(P.LEAVE_REQUEST_VIEW_ATTACHMENT);
  const canView = usePermission(P.LEAVE_REQUEST_VIEW);
  if (!canFiles && !canView) return null;
  return (
    <div style={{ marginBottom: 16 }} data-testid="leave-workflow-panel">
      {canFiles ? (
        <>
          <Typography.Text strong>{t('files.title')}</Typography.Text>
          <RequestFiles of={{ kind: 'leave', requestId: subjectId }} />
        </>
      ) : null}
      {canView ? (
        <Link to="/attendance/leave-requests/$requestId" params={{ requestId: subjectId }}>
          {t('files.openLeaveRequest')}
        </Link>
      ) : null}
    </div>
  );
}
