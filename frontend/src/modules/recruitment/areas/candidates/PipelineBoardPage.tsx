import { useState } from 'react';
import { Badge, Button, Card, Checkbox, Empty, Select, Skeleton, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { applicationsApi, TERMINAL_STAGE_TYPES, type ApplicationView, type StageView } from './api';
import { useApplications, useOpeningPipeline, useRecMutation } from './queries';
import { NS, ReasonModal, useCodeLabel, useStageName } from './components';
import { BulkOutcome } from './ApplicationsPage';
import { AddOpeningStageDrawer } from './AddOpeningStageDrawer';
import { AddApplicationDrawer } from './AddApplicationDrawer';

const CLOSED_STATUSES = ['HIRED', 'REJECTED', 'WITHDRAWN', 'CLOSED'];

function ApplicationCard({
  app,
  stages,
  canManage,
  selected,
  onSelect,
  onReject,
}: {
  app: ApplicationView;
  stages: StageView[];
  canManage: boolean;
  selected: boolean;
  onSelect: (on: boolean) => void;
  onReject: () => void;
}) {
  const { t } = useTranslation(NS);
  const name = useStageName();
  const label = useCodeLabel();
  const feedback = useFeedback();
  const move = useRecMutation((stageId: UUID) => applicationsApi.move(app.id, stageId, app.version));
  return (
    <Card size="small" style={{ marginBottom: 8 }} data-testid={`card-${app.id}`}>
      <Space direction="vertical" size={4} style={{ width: '100%' }}>
        <Space>
          {canManage ? (
            <Checkbox checked={selected} aria-label={app.candidateName} onChange={(e) => onSelect(e.target.checked)} />
          ) : null}
          <Link to="/recruitment/candidates/$candidateId" params={{ candidateId: app.candidateId }}>
            {app.candidateName}
          </Link>
        </Space>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {label('source', app.sourceChannel)} · {formatDate(app.appliedAt)}
        </Typography.Text>
        <Space size={4} wrap>
          {app.knockoutFlag ? <Tag color="orange">{t('knockout.flagged')}</Tag> : null}
          {app.status !== 'ACTIVE' ? <Tag>{label('appStatus', app.status)}</Tag> : null}
        </Space>
        {canManage && app.status === 'ACTIVE' ? (
          <Space size={4}>
            <Select<UUID>
              size="small"
              style={{ width: 150 }}
              placeholder={t('board.moveTo')}
              aria-label={t('board.moveTo')}
              loading={move.isPending}
              value={null as unknown as UUID}
              options={stages
                .filter((s) => s.id !== app.stage.id && !TERMINAL_STAGE_TYPES.includes(s.stageType))
                .map((s) => ({ value: s.id, label: name(s) }))}
              onChange={(stageId) => move.mutate(stageId, { onSuccess: () => feedback.saved(), onError: feedback.failed })}
            />
            <Button size="small" danger onClick={onReject}>
              {t('action.reject')}
            </Button>
          </Space>
        ) : null}
      </Space>
    </Card>
  );
}

/**
 * `/recruitment/openings/$openingId/board`: the opening's pipeline as columns (BR-REC-026/027/028). Moves go to any
 * non-terminal stage; reject asks for a reason; hired / rejected / withdrawn are shown as counts only.
 */
export function PipelineBoardPage({ openingId }: { openingId: UUID }) {
  const { t } = useTranslation(NS);
  const name = useStageName();
  const feedback = useFeedback();
  const canManage = usePermission(P.APPLICATION_MANAGE);
  const pipeline = useOpeningPipeline(openingId);
  const apps = useApplications({ openingId, limit: 500 });
  const [rejecting, setRejecting] = useState<UUID[] | null>(null);
  const [selected, setSelected] = useState<UUID[]>([]);
  const [target, setTarget] = useState<UUID>();
  const [outcome, setOutcome] = useState<{ ok: boolean; errorCode?: string | null }[] | null>(null);
  const [addingStage, setAddingStage] = useState(false);
  const [addingApplication, setAddingApplication] = useState(false);
  const reject = useRecMutation(({ ids, reason }: { ids: UUID[]; reason: string }) =>
    applicationsApi.bulk({ action: 'REJECT', applicationIds: ids, reasonCode: reason }),
  );
  const bulkMove = useRecMutation((stageId: UUID) => applicationsApi.bulk({ action: 'MOVE', applicationIds: selected, stageId }));

  if (pipeline.isLoading || apps.isLoading) return <Skeleton active />;
  if (pipeline.error) return <ProblemAlert error={pipeline.error} />;
  const stages = (pipeline.data ?? []).filter((s) => s.active);
  const items = apps.data?.items ?? [];
  const title = items[0]?.openingTitle ?? items[0]?.openingCode ?? t('board.title');
  const open = stages.filter((s) => !TERMINAL_STAGE_TYPES.includes(s.stageType));
  const closed = stages.filter((s) => TERMINAL_STAGE_TYPES.includes(s.stageType));
  const toggle = (id: UUID, on: boolean) => setSelected((s) => (on ? [...s, id] : s.filter((x) => x !== id)));

  return (
    <div>
      <PageHeader
        title={title}
        subTitle={t('board.subTitle')}
        breadcrumb={[{ label: t('applications.title'), to: '/recruitment/applications' }, { label: title }]}
        extra={
          canManage ? (
            <>
              <Button type="primary" onClick={() => setAddingApplication(true)}>
                {t('board.addApplication')}
              </Button>
              <Button onClick={() => setAddingStage(true)}>{t('board.addStage')}</Button>
              <Select<UUID>
                style={{ width: 200 }}
                placeholder={t('board.moveSelectedTo')}
                aria-label={t('board.moveSelectedTo')}
                value={target}
                onChange={setTarget}
                options={open.map((s) => ({ value: s.id, label: name(s) }))}
              />
              <Button
                disabled={!selected.length || !target}
                loading={bulkMove.isPending}
                onClick={() =>
                  target &&
                  bulkMove.mutate(target, {
                    onSuccess: (r) => {
                      setOutcome(r.items);
                      setSelected([]);
                    },
                    onError: feedback.failed,
                  })
                }
              >
                {t('bulk.move', { count: selected.length })}
              </Button>
              <Button danger disabled={!selected.length} onClick={() => setRejecting(selected)}>
                {t('bulk.reject', { count: selected.length })}
              </Button>
            </>
          ) : null
        }
      />
      {apps.error ? <ProblemAlert error={apps.error} /> : null}
      <BulkOutcome result={outcome} />
      <div style={{ display: 'flex', gap: 12, overflowX: 'auto', alignItems: 'flex-start' }}>
        {open.map((s) => {
          const inStage = items.filter((a) => a.stage.id === s.id && !CLOSED_STATUSES.includes(a.status));
          return (
            <Card
              key={s.id}
              size="small"
              style={{ minWidth: 240, flex: '0 0 240px', background: '#fafafa' }}
              title={
                <Space>
                  {name(s)}
                  <Badge count={inStage.length} showZero color="#1677ff" />
                </Space>
              }
            >
              {inStage.length === 0 ? <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={false} /> : null}
              {inStage.map((a) => (
                <ApplicationCard
                  key={a.id}
                  app={a}
                  stages={stages}
                  canManage={canManage}
                  selected={selected.includes(a.id)}
                  onSelect={(on) => toggle(a.id, on)}
                  onReject={() => setRejecting([a.id])}
                />
              ))}
            </Card>
          );
        })}
        <Card size="small" style={{ minWidth: 200, flex: '0 0 200px' }} title={t('board.closed')}>
          {closed.map((s) => (
            <div key={s.id} style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 8 }}>
              <span>{name(s)}</span>
              <Badge count={items.filter((a) => a.stage.id === s.id).length} showZero color="#8c8c8c" />
            </div>
          ))}
        </Card>
      </div>
      <AddOpeningStageDrawer openingId={openingId} open={addingStage} onClose={() => setAddingStage(false)} />
      <AddApplicationDrawer openingId={openingId} open={addingApplication} onClose={() => setAddingApplication(false)} />
      <ReasonModal
        open={!!rejecting}
        kind="REJECTION"
        title={t('bulk.reject', { count: rejecting?.length ?? 0 })}
        confirming={reject.isPending}
        onCancel={() => setRejecting(null)}
        onConfirm={(reason) =>
          reject.mutate(
            { ids: rejecting ?? [], reason },
            {
              onSuccess: (r) => {
                setRejecting(null);
                setSelected([]);
                setOutcome(r.items);
              },
              onError: feedback.failed,
            },
          )
        }
      />
    </div>
  );
}
