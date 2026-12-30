import { useState } from 'react';
import { Button, Card, Drawer, Empty, Select, Skeleton, Tag, Timeline, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, usePaging } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { ApplicationView } from './api';
import { useAssignedApplications, useAssignedHistory } from './queries';
import { codeOptions, formatDuration, NS, StageTag, useCodeLabel, useStageName } from './components';

const STATUSES = ['ACTIVE', 'ON_HOLD', 'OFFERED', 'READY_TO_HIRE', 'HIRED', 'REJECTED', 'WITHDRAWN', 'CLOSED'];

function AssignedDetail({ app, onClose }: { app: ApplicationView | undefined; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const name = useStageName();
  const history = useAssignedHistory(app?.id);
  return (
    <Drawer open={!!app} onClose={onClose} width={560} title={app?.candidateName} destroyOnHidden>
      {app ? (
        <>
          <DescriptionList
            column={1}
            items={[
              { label: t('field.opening'), value: app.openingTitle ?? app.openingCode },
              { label: t('field.stage'), value: <StageTag stage={app.stage} /> },
              { label: t('field.status'), value: label('appStatus', app.status) },
              { label: t('field.source'), value: label('source', app.sourceChannel) },
              { label: t('field.appliedAt'), value: formatDateTime(app.appliedAt) },
              { label: t('field.knockout'), value: app.knockoutFlag ? <Tag color="orange">{t('knockout.flagged')}</Tag> : t('knockout.clear') },
            ]}
          />
          <Typography.Title level={5} style={{ marginTop: 16 }}>
            {t('assigned.history')}
          </Typography.Title>
          {history.isLoading ? (
            <Skeleton active />
          ) : history.error ? (
            <ProblemAlert error={history.error} />
          ) : !history.data?.length ? (
            <Empty />
          ) : (
            <Timeline
              items={history.data.map((h) => ({
                key: h.id,
                children: (
                  <div>
                    <Typography.Text strong>{name(h.toStage) || label('appStatus', h.toStatus)}</Typography.Text>
                    {' · '}
                    <Typography.Text type="secondary">{formatDateTime(h.changedAt)}</Typography.Text>
                    {h.reasonCode ? <Tag color="red" style={{ marginLeft: 8 }}>{h.reasonCode}</Tag> : null}
                    {h.secondsInStage != null ? (
                      <div>
                        <Typography.Text type="secondary">
                          {t('assigned.inStage', { value: formatDuration(h.secondsInStage, t) })}
                        </Typography.Text>
                      </div>
                    ) : null}
                  </div>
                ),
              }))}
            />
          )}
        </>
      ) : null}
    </Drawer>
  );
}

/**
 * `/recruitment/assigned-applications`: what a hiring manager or interviewer may see (BR-REC-032) — only the
 * applications of openings where they are on the hiring team or an interview panel. No candidate contacts, no
 * compensation and no actions; the recruiter runs the pipeline.
 */
export function AssignedApplicationsPage() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const paging = usePaging(50);
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [open, setOpen] = useState<UUID>();
  const apps = useAssignedApplications({ status, limit: paging.size, offset: paging.page * paging.size });
  const current = apps.data?.items.find((a) => a.id === open);

  return (
    <div>
      <PageHeader title={t('assigned.title')} subTitle={t('assigned.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 200 }}
          value={status}
          options={codeOptions(STATUSES, (c) => label('appStatus', c))}
          onChange={(v?: string) => {
            paging.reset();
            setStatus(v);
          }}
        />
      </Card>
      <DataTable<ApplicationView>
        data={apps.data?.items}
        isLoading={apps.isLoading}
        error={apps.error}
        paging={{ ...paging, hasMore: apps.data?.hasMore ?? false }}
        columns={[
          {
            title: t('field.candidate'),
            dataIndex: 'candidateName',
            render: (v: string, a) => (
              <Button type="link" style={{ padding: 0 }} onClick={() => setOpen(a.id)}>
                {v}
              </Button>
            ),
          },
          { title: t('field.opening'), dataIndex: 'openingTitle', render: (v: string, a) => v ?? a.openingCode },
          { title: t('field.stage'), dataIndex: 'stage', render: (s: ApplicationView['stage']) => <StageTag stage={s} /> },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => label('appStatus', v) },
          { title: t('field.appliedAt'), dataIndex: 'appliedAt', render: (v: string) => formatDateTime(v) },
        ]}
      />
      <AssignedDetail app={current} onClose={() => setOpen(undefined)} />
    </div>
  );
}
