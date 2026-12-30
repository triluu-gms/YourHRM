import { useState } from 'react';
import { Alert, App, Button, Form, Input, List, Select, Space, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { isProblem, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { BOARD_CHANNELS, CHANNELS, MANUAL_CHANNELS, type Finding, type Opening, type Posting } from './api';
import { HiringTeamTags, RecStatus, useOrgUnitName } from './components';
import { useAddPosting, useImportApplications, useOpening, useOpeningAction, usePublishPosting, useUnpublishPosting } from './queries';
import { PLANNING_NS } from './i18n';

/**
 * One opening: details, discriminatory-content warnings (BR-REC-018), postings per channel with publish / unpublish /
 * retry and the board import (BR-REC-016, 017), open / hold / close (BR-REC-019 takes postings down).
 */
export function OpeningDetailPage({ openingId }: { openingId: UUID }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const unitName = useOrgUnitName();
  const query = useOpening(openingId);
  const act = useOpeningAction(openingId);
  const [adding, setAdding] = useState(false);
  const o = query.data;
  if (query.error) return <ProblemAlert error={query.error} />;
  if (!o) return null;
  const run = (action: 'open' | 'hold' | 'close') => act.mutateAsync({ action }).then(() => fb.done(), fb.failed);
  return (
    <div>
      <PageHeader
        breadcrumb={[{ label: t('opening.title'), to: '/recruitment/openings' }, { label: o.code }]}
        title={`${o.code} · ${o.titleVi}`}
        subTitle={<RecStatus status={o.status} />}
        extra={
          <PermissionGate anyOf={P.OPENING_UPDATE}>
            {['DRAFT', 'ON_HOLD'].includes(o.status) ? (
              <Button type="primary" onClick={() => void run('open')}>
                {t('opening.open')}
              </Button>
            ) : null}
            {o.status === 'OPEN' ? <ConfirmButton onConfirm={() => run('hold')}>{t('opening.hold')}</ConfirmButton> : null}
            {['DRAFT', 'OPEN', 'ON_HOLD'].includes(o.status) ? (
              <ConfirmButton danger onConfirm={() => run('close')}>
                {t('opening.close')}
              </ConfirmButton>
            ) : null}
          </PermissionGate>
        }
      />
      {o.contentWarnings.length > 0 ? <Warnings findings={o.contentWarnings} /> : null}
      <DescriptionList
        items={[
          {
            label: t('opening.requisition'),
            value: (
              <Link to="/recruitment/requisitions/$requisitionId" params={{ requisitionId: o.requisitionId }}>
                {o.requisitionCode}
              </Link>
            ),
          },
          {
            label: t('opening.board'),
            value: (
              <Link to="/recruitment/openings/$openingId/board" params={{ openingId: o.id }}>
                {t('opening.board')}
              </Link>
            ),
          },
          { label: t('common.orgUnit'), value: unitName(o.orgUnitId) },
          { label: t('common.vacancies'), value: o.vacancies },
          { label: t('opening.visibility'), value: t(`visibility.${o.visibility}`) },
          { label: t('opening.salaryDisplay'), value: t(`salaryDisplay.${o.salaryDisplay}`) },
          { label: t('opening.titleEn'), value: o.titleEn, hideEmpty: true },
          { label: t('team.title'), value: o.hiringTeam?.length ? <HiringTeamTags team={o.hiringTeam} /> : null, span: 3, hideEmpty: true },
          { label: t('opening.jdVi'), value: o.jdVi, span: 3, hideEmpty: true },
          { label: t('opening.requirements'), value: o.requirements, span: 3, hideEmpty: true },
        ]}
      />
      <Space style={{ marginTop: 16, marginBottom: 8 }}>
        <Typography.Title level={5} style={{ margin: 0 }}>
          {t('opening.postings')}
        </Typography.Title>
        {['DRAFT', 'OPEN', 'ON_HOLD'].includes(o.status) ? (
          <PermissionGate anyOf={P.POSTING_PUBLISH}>
            <Button size="small" icon={<PlusOutlined />} onClick={() => setAdding(true)}>
              {t('opening.addPosting')}
            </Button>
          </PermissionGate>
        ) : null}
      </Space>
      <Postings opening={o} />
      {adding ? <AddPostingDrawer opening={o} onClose={() => setAdding(false)} /> : null}
    </div>
  );
}

function Warnings({ findings }: { findings: Finding[] }) {
  const { t } = useTranslation(PLANNING_NS);
  return (
    <Alert
      type="warning"
      showIcon
      style={{ marginBottom: 16 }}
      message={t('opening.warnings')}
      description={
        <>
          <div>{t('opening.warningsHint')}</div>
          <List
            size="small"
            dataSource={findings}
            renderItem={(f) => (
              <List.Item>
                <b>{f.keyword}</b>: …{f.excerpt}…
              </List.Item>
            )}
          />
        </>
      }
    />
  );
}

function Postings({ opening }: { opening: Opening }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const publish = usePublishPosting();
  const unpublish = useUnpublishPosting();
  const importApps = useImportApplications();
  const { modal } = App.useApp();

  /** Publishes; on the BR-REC-018 warning asks for the acknowledgement and publishes again. */
  const doPublish = async (p: Posting) => {
    try {
      await publish.mutateAsync({ postingId: p.id });
      fb.done();
    } catch (e) {
      if (isProblem(e, 'discriminatory-content')) {
        modal.confirm({
          title: t('opening.acknowledgeTitle'),
          content: opening.contentWarnings.map((f) => f.keyword).join(', '),
          okText: t('opening.acknowledge'),
          onOk: () => publish.mutateAsync({ postingId: p.id, acknowledgeWarnings: true }).then(() => fb.done(), fb.failed),
        });
      } else {
        fb.failed(e);
      }
    }
  };

  return (
    <DataTable<Posting>
      data={opening.postings}
      columns={[
        { title: t('opening.channel'), key: 'ch', render: (_, p) => `${t(`channel.${p.channel}`)}${p.channelDetail ? ` (${p.channelDetail})` : ''}` },
        { title: t('common.status'), dataIndex: 'status', render: (s: string) => <RecStatus status={s} /> },
        {
          title: t('opening.url'),
          dataIndex: 'url',
          render: (u?: string | null) =>
            u ? (
              <a href={u} target="_blank" rel="noreferrer">
                {u}
              </a>
            ) : (
              '—'
            ),
        },
        { title: t('opening.expireAt'), dataIndex: 'expireAt', render: (d?: string | null) => formatDateTime(d) },
        { title: t('opening.cost'), key: 'cost', align: 'right', render: (_, p) => (p.costAmount != null ? formatMoney(p.costAmount, p.currencyCode) : '—') },
        { title: t('opening.attempts'), dataIndex: 'attempts', align: 'right' },
        {
          title: t('opening.lastError'),
          key: 'lastError',
          render: (_, p) => (
            <>
              {p.lastError ?? ''}
              {p.nextRetryAt ? (
                <div>
                  <Typography.Text type="secondary">{t('opening.nextRetryAt', { at: formatDateTime(p.nextRetryAt) })}</Typography.Text>
                </div>
              ) : null}
            </>
          ),
        },
        {
          title: '',
          key: 'actions',
          render: (_, p) => (
            <PermissionGate anyOf={P.POSTING_PUBLISH}>
              <Space>
                {['DRAFT', 'FAILED', 'UNPUBLISHED', 'EXPIRED'].includes(p.status) && opening.status === 'OPEN' ? (
                  <Button size="small" type="primary" onClick={() => void doPublish(p)}>
                    {p.status === 'DRAFT' ? t('opening.publish') : t('opening.republish')}
                  </Button>
                ) : null}
                {['DRAFT', 'PUBLISHED', 'FAILED'].includes(p.status) ? (
                  <ConfirmButton size="small" onConfirm={() => unpublish.mutateAsync(p.id).then(() => fb.done(), fb.failed)}>
                    {t('opening.unpublish')}
                  </ConfirmButton>
                ) : null}
                {BOARD_CHANNELS.includes(p.channel) && p.status === 'PUBLISHED' ? (
                  <Button
                    size="small"
                    onClick={() =>
                      importApps.mutateAsync(p.id).then((r) => fb.done(t('opening.imported', { received: r.received, imported: r.imported })), fb.failed)
                    }
                  >
                    {t('opening.import')}
                  </Button>
                ) : null}
              </Space>
            </PermissionGate>
          ),
        },
      ]}
    />
  );
}

interface PostingValues {
  channel: string;
  channelDetail?: string;
  url?: string;
  costAmount?: number;
}

function AddPostingDrawer({ opening, onClose }: { opening: Opening; onClose: () => void }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<PostingValues>();
  const channel = Form.useWatch('channel', form);
  const add = useAddPosting(opening.id);
  const submit = async () => {
    let v: PostingValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        channel: v.channel,
        channelDetail: v.channelDetail?.trim() || null,
        url: v.url?.trim() || null,
        costAmount: v.costAmount ?? null,
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('opening.addPosting')} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form<PostingValues> form={form} layout="vertical">
        <Form.Item name="channel" label={t('opening.channel')} rules={[{ required: true }]}>
          <Select options={CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))} />
        </Form.Item>
        {channel === 'OTHER' || channel === 'AGENCY' ? (
          <Form.Item name="channelDetail" label={t('opening.channelDetail')} rules={[{ required: channel === 'OTHER' }]}>
            <Input />
          </Form.Item>
        ) : null}
        {channel && MANUAL_CHANNELS.includes(channel) ? (
          <Form.Item name="url" label={t('opening.url')}>
            <Input />
          </Form.Item>
        ) : null}
        <Form.Item name="costAmount" label={t('opening.cost')}>
          <MoneyInput style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
