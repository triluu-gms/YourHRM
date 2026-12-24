import { useState } from 'react';
import { Alert, Button, Drawer, Form, Input, Modal, Select, Space, Table, Tag, Typography } from 'antd';
import { EyeOutlined, PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { PROPOSAL_STATUSES, type HeadcountProposal, type HeadcountProposalLine } from './api';
import { useApplyProposal, useDismissProposal, useHeadcountProposal, useHeadcountProposals } from './queries';
import { formatFte } from './widgets';
import { PositionForm, type PositionPrefill } from './PositionsPage';
import { POSITION_CODE_PATTERN } from './api';
import { POSITIONS_NS } from './i18n';

const STATUS_COLOR: Record<string, string> = {
  PENDING: 'gold',
  APPLIED: 'green',
  DISMISSED: 'default',
  SUPERSEDED: 'default',
};

const date = (d?: string | null) => (d ? dayjs(d).format(DATE_FORMAT) : '—');

/**
 * Headcount change proposals (C-25, CORE-P2-08): an approved staffing plan proposes absolute FTE budgets per
 * position from the plan period start. Review the lines, apply all or some of them (the position budgets are
 * overwritten as an effective-dated change), or dismiss the proposal with a reason.
 */
export function HeadcountProposalsPage({ proposalId }: { proposalId?: UUID }) {
  const { t } = useTranslation(POSITIONS_NS);
  const [status, setStatus] = useState<string | undefined>('PENDING');
  const [openId, setOpenId] = useState<UUID | undefined>(proposalId);
  const list = useHeadcountProposals(status);

  return (
    <div>
      <PageHeader
        title={t('proposal.title')}
        subTitle={t('proposal.subtitle')}
        extra={<Link to="/core/positions">{t('proposal.back')}</Link>}
      />
      <Space style={{ marginBottom: 12 }}>
        <Select
          allowClear
          style={{ width: 200 }}
          placeholder={t('proposal.allStatuses')}
          aria-label={t('field.status')}
          value={status}
          onChange={setStatus}
          options={PROPOSAL_STATUSES.map((s) => ({ value: s, label: t(`proposal.status.${s}`) }))}
        />
      </Space>
      <DataTable<HeadcountProposal>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('proposal.empty') }}
        columns={[
          {
            title: t('proposal.plan'),
            key: 'plan',
            render: (_: unknown, r: HeadcountProposal) => t('proposal.planLabel', { code: r.planCode, version: r.planVersion }),
          },
          { title: t('proposal.legalEntity'), dataIndex: 'legalEntityCode', render: (c?: string | null) => c ?? '—' },
          { title: t('proposal.effectiveDate'), dataIndex: 'effectiveDate', render: date },
          {
            title: t('proposal.lines'),
            key: 'lines',
            render: (_: unknown, r: HeadcountProposal) =>
              t('proposal.linesCount', { changes: r.changeCount, lines: r.lineCount }),
          },
          { title: t('proposal.createdAt'), dataIndex: 'createdAt', render: date },
          {
            title: t('field.status'),
            dataIndex: 'status',
            render: (s: string) => <Tag color={STATUS_COLOR[s]}>{t(`proposal.status.${s}`)}</Tag>,
          },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, r: HeadcountProposal) => (
              <Button
                type="text"
                icon={<EyeOutlined />}
                aria-label={t('proposal.open', { code: r.planCode })}
                onClick={() => setOpenId(r.id)}
              />
            ),
          },
        ]}
      />
      <ProposalDrawer id={openId} onClose={() => setOpenId(undefined)} />
    </div>
  );
}

function ProposalDrawer({ id, onClose }: { id?: UUID; onClose: () => void }) {
  const { t } = useTranslation(POSITIONS_NS);
  const fb = useFeedback();
  const navigate = useNavigate();
  const canUpdate = usePermission(P.POSITION_UPDATE);
  const canCreate = usePermission(P.POSITION_CREATE);
  const [creating, setCreating] = useState<PositionPrefill | null>(null);
  const detail = useHeadcountProposal(id);
  const apply = useApplyProposal();
  const dismiss = useDismissProposal();
  const [selected, setSelected] = useState<UUID[]>([]);
  const [dismissing, setDismissing] = useState(false);
  const [reasonForm] = Form.useForm<{ reason: string }>();
  const p = detail.data;
  const pending = p?.lines.filter((l) => l.status === 'PENDING') ?? [];
  const editable = canUpdate && p?.status === 'PENDING';

  const close = () => {
    setSelected([]);
    onClose();
    void navigate({ to: '/core/positions/headcount-proposals' });
  };

  const doApply = (lineIds?: UUID[]) => {
    if (!p) return;
    apply.mutate(
      { id: p.id, body: { lineIds, version: p.version } },
      {
        onSuccess: () => {
          fb.done(t('proposal.applied'));
          setSelected([]);
        },
        onError: fb.failed,
      },
    );
  };

  const doDismiss = async () => {
    if (!p) return;
    let reason: string;
    try {
      ({ reason } = await reasonForm.validateFields());
    } catch {
      return; // the form shows the field errors
    }
    dismiss.mutate(
      { id: p.id, body: { reason, version: p.version } },
      {
        onSuccess: () => {
          fb.done(t('proposal.dismissed'));
          setDismissing(false);
          reasonForm.resetFields();
        },
        onError: fb.failed,
      },
    );
  };

  return (
    <Drawer
      open={!!id}
      width={880}
      onClose={close}
      title={p ? t('proposal.detail', { code: p.planCode, version: p.planVersion }) : ''}
      extra={
        editable ? (
          <Space>
            <Button danger onClick={() => setDismissing(true)}>
              {t('proposal.dismiss')}
            </Button>
            {selected.length > 0 ? (
              <Button type="primary" loading={apply.isPending} onClick={() => doApply(selected)}>
                {t('proposal.apply')}
              </Button>
            ) : (
              <Button type="primary" loading={apply.isPending} disabled={pending.length === 0} onClick={() => doApply()}>
                {t('proposal.applyAll')}
              </Button>
            )}
          </Space>
        ) : null
      }
    >
      {p ? (
        <>
          <Typography.Paragraph>
            {t('proposal.legalEntity')}: <b>{p.legalEntityCode ?? '—'}</b> · {t('proposal.effectiveDate')}:{' '}
            <b>{date(p.effectiveDate)}</b> ·{' '}
            <Tag color={STATUS_COLOR[p.status]}>{t(`proposal.status.${p.status}`)}</Tag>
          </Typography.Paragraph>
          {p.decidedAt ? (
            <Alert
              style={{ marginBottom: 12 }}
              type="info"
              message={t('proposal.decided', {
                status: t(`proposal.status.${p.status}`),
                who: p.decidedByName ?? '—',
                at: date(p.decidedAt),
              })}
              description={p.decisionNote ?? undefined}
            />
          ) : null}
          <Table<HeadcountProposalLine>
            rowKey="id"
            size="small"
            pagination={false}
            dataSource={p.lines}
            rowSelection={
              editable
                ? {
                    selectedRowKeys: selected,
                    onChange: (keys) => setSelected(keys as UUID[]),
                    getCheckboxProps: (l) => ({ disabled: l.status !== 'PENDING' }),
                  }
                : undefined
            }
            columns={[
              { title: t('proposal.orgUnit'), dataIndex: 'orgUnitName', render: (n?: string | null) => n ?? '—' },
              {
                title: t('proposal.position'),
                key: 'position',
                render: (_: unknown, l: HeadcountProposalLine) =>
                  l.positionCode ? (
                    <span>
                      <code>{l.positionCode}</code> {l.positionTitle ?? ''}
                    </span>
                  ) : (
                    <Typography.Text type="secondary">
                      {t('proposal.proposedPosition', { ref: l.proposedPositionRef ?? '' })}
                    </Typography.Text>
                  ),
              },
              { title: t('proposal.plannedHc'), dataIndex: 'plannedHc', align: 'right' },
              { title: t('proposal.currentFte'), dataIndex: 'currentFte', align: 'right', render: formatFte },
              { title: t('proposal.plannedFte'), dataIndex: 'plannedFte', align: 'right', render: formatFte },
              {
                title: t('proposal.lineStatus'),
                dataIndex: 'status',
                render: (s: string, l: HeadcountProposalLine) => (
                  <span title={l.errorMessage ?? undefined}>{t(`proposal.line.${s}`)}</span>
                ),
              },
              ...(canCreate
                ? [
                    {
                      title: '',
                      key: 'create',
                      align: 'right' as const,
                      render: (_: unknown, l: HeadcountProposalLine) =>
                        l.status === 'NO_POSITION' ? (
                          <Button
                            size="small"
                            icon={<PlusOutlined />}
                            aria-label={t('proposal.createPositionFor', { ref: l.proposedPositionRef ?? '' })}
                            onClick={() => setCreating(prefillFromLine(l))}
                          >
                            {t('proposal.createPosition')}
                          </Button>
                        ) : null,
                    },
                  ]
                : []),
            ]}
          />
        </>
      ) : null}
      {creating && p ? (
        <PositionForm
          position={null}
          asOf={p.effectiveDate}
          prefill={creating}
          onClose={() => setCreating(null)}
        />
      ) : null}
      <Modal
        open={dismissing}
        title={t('proposal.dismiss')}
        okText={t('proposal.dismiss')}
        okButtonProps={{ danger: true, loading: dismiss.isPending }}
        onOk={() => void doDismiss()}
        onCancel={() => setDismissing(false)}
      >
        <Form form={reasonForm} layout="vertical">
          <Form.Item
            name="reason"
            label={t('proposal.reason')}
            rules={[{ required: true, whitespace: true, message: t('proposal.reasonRequired') }]}
          >
            <Input.TextArea rows={3} maxLength={1000} />
          </Form.Item>
        </Form>
      </Modal>
    </Drawer>
  );
}

/**
 * CORE-P2-32: the new-position form values from a plan line without a position. The plan reference becomes the
 * suggested code when it is a valid position code; the effective date is the proposal's (the form's `asOf`).
 */
export function prefillFromLine(l: HeadcountProposalLine): PositionPrefill {
  const ref = l.proposedPositionRef?.trim() || undefined;
  return {
    code: ref && POSITION_CODE_PATTERN.test(ref) ? ref : undefined,
    orgUnitId: l.orgUnitId ?? null,
    jobTitleId: l.jobTitleId ?? null,
    gradeId: l.gradeId ?? null,
    fteBudget: l.plannedFte == null ? null : Number(l.plannedFte),
    sourceRef: ref ?? null,
  };
}
