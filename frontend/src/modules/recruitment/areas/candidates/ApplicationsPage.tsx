import { useState } from 'react';
import { Alert, Button, Card, Form, Modal, Select, Space, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback, usePaging } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { applicationsApi, SOURCE_CHANNELS, type ApplicationView, type BulkMessageItem, type BulkResult } from './api';
import { useApplications, useRecMutation } from './queries';
import { ApplicationLinks, codeOptions, MessageTemplateSelect, NS, ReasonModal, StageTag, useCodeLabel } from './components';

const STATUSES = ['ACTIVE', 'ON_HOLD', 'OFFERED', 'READY_TO_HIRE', 'HIRED', 'REJECTED', 'WITHDRAWN', 'CLOSED'];

/** Per-item outcome of a bulk action: one failure never blocks the others (BR-REC-028). */
export function BulkOutcome({ result }: { result: { ok: boolean; errorCode?: string | null }[] | null }) {
  const { t } = useTranslation(NS);
  if (!result) return null;
  const failed = result.filter((r) => !r.ok);
  return (
    <Alert
      style={{ marginBottom: 12 }}
      type={failed.length ? 'warning' : 'success'}
      showIcon
      message={t('bulk.outcome', { ok: result.length - failed.length, failed: failed.length })}
      description={failed.length ? [...new Set(failed.map((f) => f.errorCode))].map((c) => <Tag key={c ?? '-'}>{c}</Tag>) : undefined}
    />
  );
}

/** `/recruitment/applications`: all applications in scope with filters and bulk reject / message (BR-REC-028/030). */
export function ApplicationsPage() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const paging = usePaging(50);
  const [filter, setFilter] = useState<{ status?: string; source?: string; knockout?: boolean }>({ status: 'ACTIVE' });
  const [selected, setSelected] = useState<UUID[]>([]);
  const [rejecting, setRejecting] = useState(false);
  const [messaging, setMessaging] = useState(false);
  const [template, setTemplate] = useState<string>();
  const [outcome, setOutcome] = useState<{ ok: boolean; errorCode?: string | null }[] | null>(null);
  const apps = useApplications({ ...filter, limit: paging.size, offset: paging.page * paging.size });
  const bulk = useRecMutation((reasonCode: string) =>
    applicationsApi.bulk({ action: 'REJECT', applicationIds: selected, reasonCode }),
  );
  const bulkMessage = useRecMutation((templateCode: string) =>
    applicationsApi.bulkMessage({ templateCode, applicationIds: selected }),
  );

  const done = (items: BulkResult['items'] | BulkMessageItem[]) => {
    setOutcome(items);
    setSelected([]);
  };

  return (
    <div>
      <PageHeader
        title={t('applications.title')}
        subTitle={t('applications.subTitle')}
        extra={
          <>
            <PermissionGate anyOf={P.CANDIDATE_MESSAGE_SEND}>
              <Button disabled={!selected.length} onClick={() => setMessaging(true)}>
                {t('bulk.message', { count: selected.length })}
              </Button>
            </PermissionGate>
            <PermissionGate anyOf={P.APPLICATION_MANAGE}>
              <Button danger disabled={!selected.length} onClick={() => setRejecting(true)}>
                {t('bulk.reject', { count: selected.length })}
              </Button>
            </PermissionGate>
          </>
        }
      />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space wrap>
          <Select
            allowClear
            aria-label={t('field.status')}
            placeholder={t('field.status')}
            style={{ width: 180 }}
            value={filter.status}
            options={codeOptions(STATUSES, (c) => label('appStatus', c))}
            onChange={(status?: string) => setFilter((f) => ({ ...f, status }))}
          />
          <Select
            allowClear
            aria-label={t('field.source')}
            placeholder={t('field.source')}
            style={{ width: 200 }}
            options={codeOptions(SOURCE_CHANNELS, (c) => label('source', c))}
            onChange={(source?: string) => setFilter((f) => ({ ...f, source }))}
          />
          <Select
            allowClear
            aria-label={t('field.knockout')}
            placeholder={t('field.knockout')}
            style={{ width: 200 }}
            options={[
              { value: 'true', label: t('knockout.flagged') },
              { value: 'false', label: t('knockout.clear') },
            ]}
            onChange={(v?: string) => setFilter((f) => ({ ...f, knockout: v === undefined ? undefined : v === 'true' }))}
          />
        </Space>
      </Card>
      <BulkOutcome result={outcome} />
      <DataTable<ApplicationView>
        data={apps.data?.items}
        isLoading={apps.isLoading}
        error={apps.error}
        paging={{ ...paging, hasMore: apps.data?.hasMore ?? false }}
        rowSelection={{ selectedRowKeys: selected, onChange: (keys) => setSelected(keys as UUID[]) }}
        columns={[
          {
            title: t('field.candidate'),
            dataIndex: 'candidateName',
            render: (v: string, a) => (
              <Link to="/recruitment/candidates/$candidateId" params={{ candidateId: a.candidateId }}>
                {v}
              </Link>
            ),
          },
          {
            title: t('field.opening'),
            dataIndex: 'openingTitle',
            render: (v: string, a) => (
              <Link to="/recruitment/openings/$openingId/board" params={{ openingId: a.openingId }}>
                {v ?? a.openingCode}
              </Link>
            ),
          },
          { title: t('field.stage'), dataIndex: 'stage', render: (s: ApplicationView['stage']) => <StageTag stage={s} /> },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => label('appStatus', v) },
          { title: t('field.source'), dataIndex: 'sourceChannel', render: (v: string) => label('source', v) },
          {
            title: t('field.knockout'),
            dataIndex: 'knockoutFlag',
            render: (v: boolean) => (v ? <Tag color="orange">{t('knockout.flagged')}</Tag> : null),
          },
          { title: t('field.appliedAt'), dataIndex: 'appliedAt', render: (v: string) => formatDateTime(v) },
          { title: t('link.column'), key: 'links', render: (_: unknown, a) => <ApplicationLinks application={a} /> },
        ]}
      />
      <ReasonModal
        open={rejecting}
        kind="REJECTION"
        title={t('bulk.reject', { count: selected.length })}
        confirming={bulk.isPending}
        onCancel={() => setRejecting(false)}
        onConfirm={(reason) =>
          bulk.mutate(reason, {
            onSuccess: (r) => {
              setRejecting(false);
              done(r.items);
            },
            onError: feedback.failed,
          })
        }
      />
      <Modal
        open={messaging}
        title={t('bulk.message', { count: selected.length })}
        okButtonProps={{ disabled: !template, loading: bulkMessage.isPending }}
        onCancel={() => setMessaging(false)}
        onOk={() =>
          template &&
          bulkMessage.mutate(template, {
            onSuccess: (r) => {
              setMessaging(false);
              done(r.map((i) => ({ ...i, ok: i.ok && i.status !== 'SKIPPED', errorCode: i.errorCode ?? (i.status === 'SKIPPED' ? 'no-address' : null) })));
            },
            onError: feedback.failed,
          })
        }
        destroyOnHidden
      >
        <Form layout="vertical">
          <Form.Item label={t('field.template')} required>
            <MessageTemplateSelect aria-label={t('field.template')} value={template} onChange={setTemplate} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
