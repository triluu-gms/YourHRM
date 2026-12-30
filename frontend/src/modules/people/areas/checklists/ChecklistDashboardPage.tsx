import { useState } from 'react';
import { Button, Checkbox, Drawer, Input, Modal, Progress as Bar, Select, Space, Table, Tag, Typography } from 'antd';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { PlusOutlined, SettingOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { PeoplePermissions as P } from '../../permissions';
import { AddTaskDrawer, StartChecklistDrawer } from './ChecklistActions';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { CHECKLIST_EVENTS, checklistApi, type ChecklistEvent, type ChecklistSummary, type TaskView } from './api';
import { CHECKLISTS_NS } from './i18n';

const keys = {
  all: ['people', 'checklists'] as const,
  dashboard: (p: object) => ['people', 'checklists', 'dashboard', p] as const,
  detail: (id: UUID) => ['people', 'checklists', 'detail', id] as const,
};

/** Checklist dashboard (BR-PPL-063): counts per event, open checklists with progress, task actions in a drawer. */
export function ChecklistDashboardPage() {
  const { t } = useTranslation(CHECKLISTS_NS);
  const [eventType, setEventType] = useState<ChecklistEvent | undefined>();
  const [overdueOnly, setOverdueOnly] = useState(false);
  const [includeClosed, setIncludeClosed] = useState(false);
  const [openId, setOpenId] = useState<UUID | null>(null);
  const [starting, setStarting] = useState(false);
  const [addingTo, setAddingTo] = useState<UUID | null>(null);
  const params = { eventType, overdueOnly, includeClosed };
  const query = useQuery({ queryKey: keys.dashboard(params), queryFn: () => checklistApi.dashboard(params) });

  return (
    <div>
      <PageHeader
        title={t('title')}
        extra={
          <>
            <PermissionGate anyOf={P.CHECKLIST_TEMPLATE_VIEW}>
              <Link to="/people/checklist-templates">
                <Button icon={<SettingOutlined />}>{t('templates.title')}</Button>
              </Link>
            </PermissionGate>
            <PermissionGate anyOf={P.CHECKLIST_UPDATE}>
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setStarting(true)}>
                {t('start.title')}
              </Button>
            </PermissionGate>
          </>
        }
      >
        <Space wrap>
          <Select<ChecklistEvent>
            allowClear
            aria-label={t('field.event')}
            placeholder={t('allEvents')}
            style={{ width: 200 }}
            value={eventType}
            onChange={setEventType}
            options={CHECKLIST_EVENTS.map((e) => ({ value: e, label: t(`event.${e}`) }))}
          />
          <Checkbox checked={overdueOnly} onChange={(e) => setOverdueOnly(e.target.checked)}>
            {t('overdueOnly')}
          </Checkbox>
          <Checkbox checked={includeClosed} onChange={(e) => setIncludeClosed(e.target.checked)}>
            {t('includeClosed')}
          </Checkbox>
        </Space>
        {query.data ? (
          <Space style={{ marginTop: 12 }} wrap>
            {CHECKLIST_EVENTS.map((e) => (
              <Tag key={e}>
                {t(`event.${e}`)}: {t('counts', query.data.countsByEvent[e] ?? { open: 0, overdue: 0, completed: 0 })}
              </Tag>
            ))}
          </Space>
        ) : null}
      </PageHeader>
      <DataTable<ChecklistSummary>
        data={query.data?.checklists}
        isLoading={query.isLoading}
        error={query.error}
        onRow={(row) => ({ style: { cursor: 'pointer' }, onClick: () => setOpenId(row.id) })}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, r) => `${r.employeeNo} · ${r.employeeName}` },
          { title: t('field.event'), dataIndex: 'eventType', render: (v: ChecklistEvent) => t(`event.${v}`) },
          { title: t('field.anchorDate'), dataIndex: 'anchorDate', render: (v?: string | null) => formatDate(v) },
          {
            title: t('field.progress'),
            key: 'progress',
            render: (_, r) => (
              <Space>
                <Bar percent={r.progress.total ? Math.round((r.progress.done * 100) / r.progress.total) : 0} size="small" style={{ width: 120 }} />
                {r.progress.overdue > 0 ? <Tag color="red">{t('overdue')}: {r.progress.overdue}</Tag> : null}
              </Space>
            ),
          },
          { title: t('field.nextDue'), dataIndex: 'nextDueDate', render: (v?: string | null) => formatDate(v) },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => t(`status.${v}`) },
        ]}
      />
      {openId ? <ChecklistDrawer id={openId} onClose={() => setOpenId(null)} onAddTask={() => setAddingTo(openId)} /> : null}
      {addingTo ? <AddTaskDrawer checklistId={addingTo} open onClose={() => setAddingTo(null)} /> : null}
      <StartChecklistDrawer open={starting} onClose={() => setStarting(false)} onStarted={(c) => setOpenId(c.id)} />
    </div>
  );
}

function ChecklistDrawer({ id, onClose, onAddTask }: { id: UUID; onClose: () => void; onAddTask: () => void }) {
  const { t } = useTranslation(CHECKLISTS_NS);
  const qc = useQueryClient();
  const feedback = useFeedback();
  const [waiving, setWaiving] = useState<TaskView | null>(null);
  const [reason, setReason] = useState('');
  const query = useQuery({ queryKey: keys.detail(id), queryFn: () => checklistApi.get(id) });
  const refresh = () => void qc.invalidateQueries({ queryKey: keys.all });
  const complete = useMutation({
    mutationFn: (task: TaskView) => checklistApi.complete(task.id, task.version),
    onSuccess: () => {
      feedback.saved();
      refresh();
    },
    onError: feedback.failed,
  });
  const waive = useMutation({
    mutationFn: () => checklistApi.waive(waiving!.id, waiving!.version, reason),
    onSuccess: () => {
      setWaiving(null);
      setReason('');
      refresh();
    },
    onError: feedback.failed,
  });
  const c = query.data;
  return (
    <Drawer open width={760} onClose={onClose} title={c ? `${c.title ?? t(`event.${c.eventType}`)} · ${c.employeeNo}` : ''}>
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {c && (c.status === 'OPEN' || c.status === 'COMPLETED') ? (
        <PermissionGate anyOf={P.CHECKLIST_UPDATE}>
          <Button icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={onAddTask}>
            {t('addTask.title')}
          </Button>
        </PermissionGate>
      ) : null}
      <Table<TaskView>
        rowKey="id"
        size="small"
        pagination={false}
        loading={query.isLoading}
        dataSource={c?.tasks ?? []}
        columns={[
          {
            title: t('field.task'),
            key: 'title',
            render: (_, task) => (
              <Space direction="vertical" size={0}>
                <Typography.Text>{task.title}</Typography.Text>
                {task.mandatory ? <Typography.Text type="secondary">{t('mandatory')}</Typography.Text> : null}
              </Space>
            ),
          },
          { title: t('field.owner'), dataIndex: 'ownerRoleCode' },
          {
            title: t('field.due'),
            dataIndex: 'dueDate',
            render: (v: string | null, task) => <span style={task.overdue ? { color: 'red' } : undefined}>{formatDate(v)}</span>,
          },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => t(`status.${v}`) },
          {
            key: 'actions',
            render: (_, task) =>
              task.status === 'OPEN' && task.canAct ? (
                <Space>
                  <Button size="small" type="primary" loading={complete.isPending} onClick={() => complete.mutate(task)}>
                    {t('action.complete')}
                  </Button>
                  <Button size="small" onClick={() => setWaiving(task)}>
                    {t('action.waive')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      <Modal
        open={waiving !== null}
        title={t('waiveTitle')}
        okButtonProps={{ disabled: !reason.trim(), loading: waive.isPending }}
        onOk={() => waive.mutate()}
        onCancel={() => setWaiving(null)}
      >
        <Input.TextArea aria-label={t('field.reason')} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Modal>
    </Drawer>
  );
}
