import { useMemo, useState } from 'react';
import { Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { CorePermissions as P } from '../../permissions';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime, localizedName } from '@/shared/format';
import { processTypesQuery, tasksQuery, useBulkApprove } from './queries';
import { SummaryCell, WorkflowStatusTag, processName, summaryEmployee } from './common';
import { TaskActionDrawer } from './TaskActionDrawer';
import { ReassignTaskDrawer } from './ReassignTaskDrawer';
import type { TaskItem } from './api';
import './i18n';

/** Unified approval inbox (US-CORE-059): the caller's pending tasks across modules, with bulk approve (US-CORE-055). */
export function TasksPage() {
  const { t, i18n } = useTranslation('core-workflow');
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const [processType, setProcessType] = useState<string | undefined>();
  const [selected, setSelected] = useState<UUID[]>([]);
  const [acting, setActing] = useState<TaskItem | null>(null);
  const [reassigning, setReassigning] = useState<TaskItem | null>(null);
  const [bulkOpen, setBulkOpen] = useState(false);
  const [bulkComment, setBulkComment] = useState('');

  const tasks = useQuery(tasksQuery(processType));
  // The full catalogue needs the definition permission (approvers often lack it, FE-BUG-021): without it the filter
  // offers only the process types of the caller's own tasks.
  const canListProcessTypes = usePermission(P.WORKFLOW_DEFINITION_VIEW);
  const processTypes = useQuery({ ...processTypesQuery, enabled: canListProcessTypes });
  const bulk = useBulkApprove();

  const processOptions = useMemo(() => {
    const fromTasks = new Map<string, { nameVi: string; nameEn?: string | null }>();
    for (const task of tasks.data ?? []) {
      fromTasks.set(task.processTypeCode, { nameVi: task.processNameVi, nameEn: task.processNameEn });
    }
    for (const pt of processTypes.data ?? []) {
      if (!fromTasks.has(pt.code)) fromTasks.set(pt.code, { nameVi: pt.nameVi, nameEn: pt.nameEn });
    }
    return [...fromTasks.entries()].map(([code, n]) => ({ value: code, label: localizedName(n, i18n.language) || code }));
  }, [tasks.data, processTypes.data, i18n.language]);

  const taskLabel = (taskId: UUID) => {
    const task = tasks.data?.find((x) => x.taskId === taskId);
    if (!task) return tc('common.unknownRef');
    const process = localizedName({ nameVi: task.processNameVi, nameEn: task.processNameEn }, i18n.language) || task.processTypeCode;
    return [process, task.requesterName, formatDateTime(task.submittedAt)].filter(Boolean).join(' · ');
  };

  const runBulk = async () => {
    try {
      const results = await bulk.mutateAsync({ taskIds: selected, comment: bulkComment.trim() || null });
      const approved = results.filter((r) => r.approved).length;
      fb.done(t('tasks.bulkResult', { approved, total: results.length }));
      const failed = results.filter((r) => !r.approved);
      if (failed.length > 0) {
        Modal.warning({
          title: t('tasks.bulkFailed', { errors: '' }).replace(/:\s*$/, ''),
          content: (
            <ul style={{ paddingLeft: 16 }}>
              {failed.map((r) => (
                <li key={r.taskId}>
                  {taskLabel(r.taskId)}: {r.error ?? tc('error.generic')}
                </li>
              ))}
            </ul>
          ),
        });
      }
      setSelected([]);
      setBulkOpen(false);
      setBulkComment('');
    } catch (error) {
      fb.failed(error);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('tasks.title')}
        subTitle={t('tasks.subtitle')}
        extra={
          <Button type="primary" disabled={selected.length === 0} onClick={() => setBulkOpen(true)}>
            {t('tasks.bulkApprove')}
            {selected.length > 0 ? ` (${selected.length})` : ''}
          </Button>
        }
      >
        <Space wrap>
          <Select
            aria-label={t('tasks.processType')}
            allowClear
            placeholder={t('tasks.allProcessTypes')}
            style={{ minWidth: 240 }}
            value={processType}
            onChange={(v) => {
              setProcessType(v);
              setSelected([]);
            }}
            options={processOptions}
          />
          <Button onClick={() => void tasks.refetch()}>{tc('action.refresh')}</Button>
        </Space>
      </PageHeader>

      <DataTable<TaskItem>
        data={tasks.data}
        isLoading={tasks.isLoading}
        error={tasks.error}
        rowKey="taskId"
        locale={{ emptyText: t('tasks.empty') }}
        rowSelection={{ selectedRowKeys: selected, onChange: (keys) => setSelected(keys as UUID[]) }}
        columns={[
          {
            title: t('tasks.process'),
            key: 'process',
            render: (_, row) => (
              <div>
                <Typography.Text strong>{processName(row, i18n.language)}</Typography.Text>
                <br />
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {t('tasks.step')} {row.stepNo}
                  {row.stepNameVi ? ` – ${row.stepNameVi}` : ''}
                </Typography.Text>
                <TaskTags task={row} />
              </div>
            ),
          },
          { title: t('tasks.employee'), key: 'employee', render: (_, row) => summaryEmployee(row.summary) ?? '—' },
          { title: t('tasks.requester'), key: 'requester', render: (_, row) => row.requesterName ?? row.requesterUserId },
          { title: t('tasks.summary'), key: 'summary', render: (_, row) => <SummaryCell summary={row.summary} withEmployee={false} /> },
          { title: t('tasks.submittedAt'), key: 'submittedAt', render: (_, row) => formatDateTime(row.submittedAt) },
          { title: t('tasks.assignedAt'), key: 'assignedAt', render: (_, row) => formatDateTime(row.assignedAt) },
          {
            title: t('tasks.dueAt'),
            key: 'dueAt',
            render: (_, row) =>
              row.dueAt ? (
                <Typography.Text type={row.overdue ? 'danger' : undefined}>{formatDateTime(row.dueAt)}</Typography.Text>
              ) : (
                '—'
              ),
          },
          { title: tc('field.status'), key: 'status', render: (_, row) => <WorkflowStatusTag status={row.instanceStatus} /> },
          {
            title: tc('field.actions'),
            key: 'actions',
            fixed: 'right',
            render: (_, row) => (
              <Space size="small" wrap>
                <Button type="primary" size="small" onClick={() => setActing(row)}>
                  {row.stepType === 'FYI' ? t('tasks.acknowledge') : t('tasks.act')}
                </Button>
                <PermissionGate anyOf={[P.WORKFLOW_REASSIGN, P.WORKFLOW_ADMIN]}>
                  <Button size="small" onClick={() => setReassigning(row)}>
                    {t('tasks.reassign')}
                  </Button>
                </PermissionGate>
                <Link to="/core/workflow/instances/$instanceId" params={{ instanceId: row.instanceId }}>
                  {t('tasks.openRequest')}
                </Link>
              </Space>
            ),
          },
        ]}
      />

      <TaskActionDrawer task={acting} open={acting !== null} onClose={() => setActing(null)} onDone={() => setSelected([])} />
      <ReassignTaskDrawer task={reassigning} open={reassigning !== null} onClose={() => setReassigning(null)} />

      <Modal
        open={bulkOpen}
        title={t('tasks.bulkApproveTitle', { count: selected.length })}
        okText={tc('action.approve')}
        cancelText={tc('action.cancel')}
        confirmLoading={bulk.isPending}
        onOk={() => void runBulk()}
        onCancel={() => setBulkOpen(false)}
      >
        <Typography.Paragraph type="secondary">{t('tasks.bulkApproveDescription')}</Typography.Paragraph>
        <label htmlFor="bulk-comment" style={{ display: 'block', marginBottom: 4 }}>
          {tc('field.comment')}
        </label>
        <Input.TextArea id="bulk-comment" rows={3} maxLength={4000} value={bulkComment} onChange={(e) => setBulkComment(e.target.value)} />
      </Modal>
    </div>
  );
}

/** Information-only, delegated and overdue markers of an inbox row (BR-CORE-053/055/057); text, not colour only. */
export function TaskTags({ task }: { task: TaskItem }) {
  const { t } = useTranslation('core-workflow');
  const tags: { key: string; color?: string; text: string }[] = [];
  if (task.stepType === 'FYI') tags.push({ key: 'fyi', color: 'blue', text: t('tasks.fyi') });
  if (task.branchKey) tags.push({ key: 'branch', text: t('tasks.branch', { branch: task.branchKey }) });
  if (task.onBehalfOfName) tags.push({ key: 'obo', color: 'purple', text: t('tasks.onBehalfOf', { name: task.onBehalfOfName }) });
  if (task.delegatedToName) tags.push({ key: 'to', color: 'geekblue', text: t('tasks.delegatedTo', { name: task.delegatedToName }) });
  if (task.overdue) tags.push({ key: 'overdue', color: 'red', text: t('tasks.overdue') });
  if (tags.length === 0) return null;
  return (
    <div style={{ marginTop: 4 }}>
      <Space size={[4, 4]} wrap>
        {tags.map((x) => (
          <Tag key={x.key} color={x.color} style={{ marginInlineEnd: 0 }}>
            {x.text}
          </Tag>
        ))}
      </Space>
    </div>
  );
}
