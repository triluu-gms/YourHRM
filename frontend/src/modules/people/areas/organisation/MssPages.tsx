import { useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, Select, Switch, Tag, Tree } from 'antd';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { EmployeeSelect, GradeSelect, JobTitleName, JobTitleSelect, LocationSelect, OrgUnitName, OrgUnitSelect, toIsoDate, UUID_PATTERN } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import type { Delegation, ManagerChange, TeamMember } from './api';
import { useDelegate, useDelegations, useInitiate, useManagerReasons, useRevokeDelegation, useTeam } from './queries';
import './i18n';

interface TreeNode {
  key: string;
  title: string;
  children: TreeNode[];
}

/** The org chart of the team: each member under its manager (members whose manager is not in the team are roots). */
export function teamTree(members: TeamMember[]): TreeNode[] {
  const nodes = new Map<UUID, TreeNode>();
  members.forEach((m) => nodes.set(m.employmentId, { key: m.employmentId, title: `${m.employeeNo} – ${m.fullName}`, children: [] }));
  const roots: TreeNode[] = [];
  members.forEach((m) => {
    const parent = m.managerEmploymentId ? nodes.get(m.managerEmploymentId) : undefined;
    (parent ? parent.children : roots).push(nodes.get(m.employmentId)!);
  });
  return roots;
}

/** BR-PPL-121: my team (direct or all reports), its org chart and change requests for a report. */
export function MssTeamPage() {
  const { t } = useTranslation('people-org');
  const [all, setAll] = useState(false);
  const team = useTeam(all);
  const canInitiate = usePermission(P.MSS_CHANGE_INITIATE);
  const [changing, setChanging] = useState<TeamMember | null>(null);
  const members = team.data?.members ?? [];
  return (
    <div>
      <PageHeader
        title={t('mss.team')}
        subTitle={t('mss.intro')}
        extra={
          <span>
            <Switch checked={all} onChange={setAll} /> {t('mss.allReports')}
          </span>
        }
      />
      <DataTable<TeamMember>
        rowKey="employmentId"
        data={members}
        isLoading={team.isLoading}
        error={team.error}
        locale={{ emptyText: t('mss.emptyTeam') }}
        columns={[
          { title: t('common.employee'), key: 'employee', render: (_, m) => `${m.employeeNo} – ${m.fullName}` },
          { title: t('common.orgUnit'), dataIndex: 'orgUnitId', render: (id: UUID | null) => <OrgUnitName id={id} /> },
          { title: t('common.jobTitle'), dataIndex: 'jobTitleId', render: (id: UUID | null) => <JobTitleName id={id} /> },
          { title: '', dataIndex: 'direct', render: (d: boolean) => <Tag color={d ? 'blue' : 'default'}>{d ? t('mss.direct') : t('mss.indirect')}</Tag> },
          { title: t('mss.hireDate'), dataIndex: 'hireDate', render: (v: string) => formatDate(v) },
          {
            title: t('common.actions'),
            key: 'actions',
            render: (_, m) =>
              canInitiate ? (
                <Button type="link" size="small" onClick={() => setChanging(m)}>
                  {t('mss.initiate')}
                </Button>
              ) : null,
          },
        ]}
      />
      {all && members.length ? <Tree style={{ marginTop: 16 }} defaultExpandAll treeData={teamTree(members)} /> : null}
      <InitiateDrawer member={changing} onClose={() => setChanging(null)} />
    </div>
  );
}

interface ChangeValues extends Omit<ManagerChange, 'effectiveDate'> {
  effectiveDate: Dayjs;
}

function InitiateDrawer({ member, onClose }: { member: TeamMember | null; onClose: () => void }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const [form] = Form.useForm<ChangeValues>();
  const reasons = useManagerReasons();
  const initiate = useInitiate();
  const submit = async () => {
    if (!member) return;
    let v: ChangeValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const r = await initiate.mutateAsync({
        employmentId: member.employmentId,
        change: { ...v, effectiveDate: toIsoDate(v.effectiveDate)!, comment: v.comment?.trim() || null },
      });
      fb.done(t('mss.initiated', { status: r.status }));
      form.resetFields();
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <FormDrawer
      open={member !== null}
      onClose={onClose}
      title={member ? t('mss.initiateTitle', { name: member.fullName }) : ''}
      onSubmit={() => void submit()}
      submitting={initiate.isPending}
      error={initiate.error}
      width={480}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="reasonCode" label={t('common.reason')} rules={[{ required: true }]}>
          <Select options={(reasons.data ?? []).map((r) => ({ value: r, label: t(`mss.reasons.${r}`, { defaultValue: r }) }))} />
        </Form.Item>
        <Form.Item name="effectiveDate" label={t('common.effectiveDate')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="orgUnitId" label={t('common.orgUnit')}>
          <OrgUnitSelect />
        </Form.Item>
        <Form.Item name="jobTitleId" label={t('common.jobTitle')}>
          <JobTitleSelect />
        </Form.Item>
        <Form.Item name="gradeId" label={t('common.grade')}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name="managerEmploymentId" label={t('common.manager')}>
          <EmployeeSelect />
        </Form.Item>
        <Form.Item name="locationId" label={t('common.location')}>
          <LocationSelect />
        </Form.Item>
        <Form.Item name="comment" label={t('common.comment')} rules={[{ max: 2000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** BR-PPL-122: delegate my approvals for a period (Core workflow delegation). */
export function MssDelegationsPage() {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const query = useDelegations();
  const revoke = useRevokeDelegation();
  const [creating, setCreating] = useState(false);
  const available = query.data?.available ?? true;
  return (
    <div>
      <PageHeader
        title={t('mss.delegations')}
        subTitle={t('mss.delegationsIntro')}
        extra={
          <Button type="primary" disabled={!available} onClick={() => setCreating(true)}>
            {t('mss.newDelegation')}
          </Button>
        }
      />
      {!available ? <Alert type="info" showIcon message={t('mss.unavailable')} style={{ marginBottom: 12 }} /> : null}
      <DataTable<Delegation>
        data={query.data?.items}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: t('mss.delegate'), dataIndex: 'delegateUserId' },
          { title: t('mss.processTypes'), dataIndex: 'processTypeCodes', render: (c: string[]) => (c.length ? c.join(', ') : '*') },
          { title: t('common.from'), dataIndex: 'validFrom', render: (v: string) => formatDate(v) },
          { title: t('mss.validTo'), dataIndex: 'validTo', render: (v: string) => formatDate(v) },
          { title: t('common.reason'), dataIndex: 'reason' },
          { title: t('common.status'), dataIndex: 'status', render: (s: Delegation['status']) => t(`mss.statuses.${s}`) },
          {
            title: t('common.actions'),
            key: 'actions',
            render: (_, d) =>
              d.status === 'ACTIVE' || d.status === 'SCHEDULED' ? (
                <ConfirmButton
                  type="link"
                  size="small"
                  title={t('mss.revokeConfirm')}
                  onConfirm={async () => {
                    try {
                      await revoke.mutateAsync(d.id);
                      fb.done(t('mss.revoked'));
                    } catch (e) {
                      fb.failed(e);
                    }
                  }}
                >
                  {t('mss.revoke')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
      <DelegationDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface DelegationValues {
  delegateUserId: UUID;
  processTypeCodes?: string[];
  includePending?: boolean;
  validFrom: Dayjs;
  validTo: Dayjs;
  reason: string;
}

function DelegationDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const [form] = Form.useForm<DelegationValues>();
  const delegate = useDelegate();
  const submit = async () => {
    let v: DelegationValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await delegate.mutateAsync({
        delegateUserId: v.delegateUserId.trim(),
        processTypeCodes: v.processTypeCodes ?? [],
        includePending: !!v.includePending,
        validFrom: toIsoDate(v.validFrom)!,
        validTo: toIsoDate(v.validTo)!,
        reason: v.reason.trim(),
      });
      fb.done(t('mss.created'));
      form.resetFields();
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('mss.newDelegation')} onSubmit={() => void submit()} submitting={delegate.isPending} error={delegate.error} width={440}>
      <Form form={form} layout="vertical">
        {/* PPL-INTEGRATE: a user picker once Core exposes the user lookup to People */}
        <Form.Item name="delegateUserId" label={t('mss.delegate')} rules={[{ required: true, pattern: UUID_PATTERN }]}>
          <Input />
        </Form.Item>
        <Form.Item name="processTypeCodes" label={t('mss.processTypes')}>
          <Select mode="tags" />
        </Form.Item>
        <Form.Item name="includePending" valuePropName="checked">
          <Checkbox>{t('mss.includePending')}</Checkbox>
        </Form.Item>
        <Form.Item name="validFrom" label={t('common.from')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="validTo" label={t('mss.validTo')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, whitespace: true }, { max: 1000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
