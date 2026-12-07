import { useState } from 'react';
import { Alert, Button, Card, Form, Input, InputNumber, Space, Tabs, Typography } from 'antd';
import { EditOutlined } from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { AsOfPicker, ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, today } from '@/shared/format';
import { LegalEntityName, PayStatusTag, UserName, UserSelect, useName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { AccessEntry, PayGroup, PayPeriod } from './api';
import {
  useAccess,
  useCalendars,
  useGenerateCalendar,
  useGrantAccess,
  useLockStatus,
  usePayGroup,
  usePublishCalendar,
  useRevokeAccess,
} from './queries';
import { PayGroupDrawer, StdDayMethodDrawer } from './forms';
import { StdDayLabel, WarningTags } from './components';
import { GROUPS_NS } from './i18n';

/** One pay group: settings, pay calendars per year, access to a confidential group, lock status of its legal entity. */
export function PayGroupDetailPage({ payGroupId }: { payGroupId: UUID }) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const name = useName();
  const query = usePayGroup(payGroupId);
  const [editing, setEditing] = useState(false);
  const [changingMethod, setChangingMethod] = useState(false);
  const g = query.data;

  return (
    <div>
      <PageHeader
        title={g ? `${g.code} – ${name(g)}` : tg('group.title')}
        breadcrumb={[{ label: tg('group.title'), to: '/payroll/pay-groups' }, { label: g?.code ?? '…' }]}
        extra={
          g ? (
            <PermissionGate anyOf={P.PAYGROUP_UPDATE}>
              <Space>
                <Button onClick={() => setChangingMethod(true)}>{tg('method.button')}</Button>
                <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                  {t('action.edit')}
                </Button>
              </Space>
            </PermissionGate>
          ) : null
        }
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {g ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.code'), value: <code>{g.code}</code> },
              { label: t('field.legalEntity'), value: <LegalEntityName id={g.legalEntityId} /> },
              { label: t('field.nameVi'), value: g.nameVi },
              { label: t('field.nameEn'), value: g.nameEn },
              { label: tg('field.periodStartDay'), value: g.periodStartDay === 1 ? tg('group.calendarMonth') : tg('group.periodFrom', { day: g.periodStartDay }) },
              { label: tg('field.payDay'), value: tg(g.payDayMonthOffset === 1 ? 'group.payDayNext' : 'group.payDaySame', { day: g.payDay }) },
              { label: tg('field.attendanceCutoffDay'), value: g.attendanceCutoffDay ?? tg('group.periodEnd') },
              { label: tg('field.otCutoffDay'), value: g.otCutoffDay ?? tg('group.sameAsAttendance') },
              { label: tg('field.deadlines'), value: tg('group.deadlines', { close: g.attCloseOffsetWd, approval: g.approvalOffsetWd }) },
              { label: tg('field.stdDayMethod'), value: <StdDayLabel method={g.stdDayMethod} value={g.stdDayValue} /> },
              { label: tg('field.approvalFlowCode'), value: g.approvalFlowCode, hideEmpty: true },
              { label: tg('field.payslipTemplateCode'), value: g.payslipTemplateCode, hideEmpty: true },
              { label: tg('field.confidential'), value: g.confidential ? t('common.yes') : t('common.no') },
              { label: t('field.status'), value: <StatusTag status={g.status} /> },
            ]}
          />
          <Tabs
            items={[
              { key: 'calendars', label: tg('calendar.tab'), children: <CalendarsTab group={g} /> },
              { key: 'lock', label: tg('lock.tab'), children: <LockTab group={g} /> },
              ...(g.confidential ? [{ key: 'access', label: tg('access.tab'), children: <AccessTab group={g} /> }] : []),
            ]}
          />
          {editing ? <PayGroupDrawer group={g} onClose={() => setEditing(false)} /> : null}
          {changingMethod ? <StdDayMethodDrawer group={g} onClose={() => setChangingMethod(false)} /> : null}
        </>
      ) : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ calendars

function CalendarsTab({ group }: { group: PayGroup }) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const fb = useFeedback();
  const calendars = useCalendars(group.id);
  const generate = useGenerateCalendar(group.id);
  const publish = usePublishCalendar(group.id);
  const canUpdate = usePermission(P.PAYGROUP_UPDATE);
  const canPublish = usePermission(P.CALENDAR_PUBLISH);
  const [year, setYear] = useState(dayjs().year());
  const all = calendars.data ?? [];
  const current = all.filter((c) => c.calendarYear === year).sort((a, b) => b.version - a.version)[0];
  const years = Array.from(new Set([...all.map((c) => c.calendarYear), year])).sort();

  const act = async (fn: () => Promise<unknown>, done: string) => {
    try {
      await fn();
      fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <Space wrap style={{ marginBottom: 12 }}>
        <Typography.Text>{tg('calendar.year')}</Typography.Text>
        <InputNumber aria-label={tg('calendar.year')} min={2000} max={2100} precision={0} value={year} onChange={(v) => v && setYear(v)} />
        <Typography.Text type="secondary">{years.filter((y) => y !== year).join(' · ')}</Typography.Text>
        {canUpdate && group.status === 'ACTIVE' ? (
          <ConfirmButton
            loading={generate.isPending}
            title={current ? tg('calendar.regenerateConfirm', { year }) : tg('calendar.generateConfirm', { year })}
            onConfirm={() => act(() => generate.mutateAsync(year), tg('calendar.generated'))}
          >
            {current ? tg('calendar.regenerate') : tg('calendar.generate')}
          </ConfirmButton>
        ) : null}
        {canPublish && current && current.status === 'DRAFT' ? (
          <ConfirmButton
            type="primary"
            loading={publish.isPending}
            title={tg('calendar.publishConfirm', { year })}
            description={tg('calendar.publishHint')}
            onConfirm={() => act(() => publish.mutateAsync(year), tg('calendar.published'))}
          >
            {tg('calendar.publish')}
          </ConfirmButton>
        ) : null}
      </Space>
      {calendars.error ? <ProblemAlert error={calendars.error} /> : null}
      {current ? (
        <>
          <Space style={{ marginBottom: 8 }} wrap>
            <PayStatusTag status={current.status} />
            {current.publishedAt ? <Typography.Text type="secondary">{tg('calendar.publishedAt', { at: formatDateTime(current.publishedAt) })}</Typography.Text> : null}
            <WarningTags codes={current.warnings} />
          </Space>
          <DataTable<PayPeriod>
            data={current.periods}
            columns={[
              { title: tg('period.month'), dataIndex: 'periodMonth', render: (d: string) => dayjs(d).format('MM/YYYY') },
              { title: tg('period.range'), key: 'range', render: (_, p) => `${formatDate(p.periodStart)} – ${formatDate(p.periodEnd)}` },
              { title: tg('period.attendanceCutoff'), dataIndex: 'attendanceCutoffDate', render: (d?: string | null) => formatDate(d) },
              {
                title: tg('period.ot'),
                key: 'ot',
                render: (_, p) => (p.otPeriodStart ? `${formatDate(p.otPeriodStart)} – ${formatDate(p.otPeriodEnd)}` : null),
              },
              { title: tg('period.attClose'), dataIndex: 'attCloseDeadline', render: (d?: string | null) => formatDate(d) },
              { title: tg('period.approval'), dataIndex: 'approvalDeadline', render: (d?: string | null) => formatDate(d) },
              { title: tg('period.payDate'), dataIndex: 'payDate', render: (d: string) => formatDate(d) },
              { title: tg('field.stdDayMethod'), key: 'std', render: (_, p) => <StdDayLabel method={p.stdDayMethod} value={p.stdDayValue} /> },
              {
                title: t('field.status'),
                key: 'status',
                render: (_, p) => (
                  <Space size={[0, 4]} wrap>
                    <PayStatusTag status={p.status} />
                    {p.usedByRun ? <Typography.Text type="secondary">{tg('period.usedByRun')}</Typography.Text> : null}
                    <WarningTags codes={p.warnings} />
                  </Space>
                ),
              },
            ]}
          />
        </>
      ) : calendars.isLoading ? null : (
        <Alert type="info" showIcon message={tg('calendar.none', { year })} />
      )}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ lock

function LockTab({ group }: { group: PayGroup }) {
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t } = useTranslation();
  const [asOf, setAsOf] = useState(today());
  const lock = useLockStatus(group.legalEntityId, asOf);
  const s = lock.data;
  return (
    <div>
      <Typography.Paragraph type="secondary">{tg('lock.hint')}</Typography.Paragraph>
      <Space style={{ marginBottom: 12 }}>
        <AsOfPicker value={asOf} onChange={setAsOf} />
      </Space>
      {lock.error ? <ProblemAlert error={lock.error} /> : null}
      {s ? (
        <>
          <Alert
            style={{ marginBottom: 12 }}
            type={s.locked ? 'warning' : 'success'}
            showIcon
            message={
              s.locked
                ? tg('lock.locked', { date: formatDate(s.lockedThrough) })
                : s.lockedThrough
                  ? tg('lock.openAfter', { date: formatDate(s.lockedThrough) })
                  : tg('lock.neverLocked')
            }
            description={s.unlocking ? tg('lock.unlocking') : undefined}
          />
          <DataTable
            rowKey="payGroupId"
            data={s.groups}
            columns={[
              { title: tg('field.payGroup'), dataIndex: 'payGroupCode', render: (c: string) => <code>{c}</code> },
              { title: tg('lock.lockedThrough'), dataIndex: 'lockedThrough', render: (d?: string | null) => formatDate(d) },
              { title: tg('lock.runStatus'), dataIndex: 'lockedStatus', render: (st?: string | null) => (st ? t(`status.${st}`, { defaultValue: st }) : null) },
              {
                title: tg('lock.unlockingFrom'),
                key: 'unl',
                render: (_, r: { unlocking: boolean; unlockingFrom?: string | null }) => (r.unlocking ? formatDate(r.unlockingFrom) : null),
              },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ access

function AccessTab({ group }: { group: PayGroup }) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const fb = useFeedback();
  const canManage = usePermission(P.PAYGROUP_CONFIDENTIAL);
  const access = useAccess(group.id, true);
  const grant = useGrantAccess(group.id);
  const revoke = useRevokeAccess(group.id);
  const [form] = Form.useForm<{ userAccountId: UUID; note?: string }>();

  return (
    <div>
      <Typography.Paragraph type="secondary">{tg('access.hint')}</Typography.Paragraph>
      {canManage ? (
        <Card size="small" style={{ marginBottom: 12 }}>
          <Form
            form={form}
            layout="inline"
            onFinish={async (v) => {
              try {
                await grant.mutateAsync({ userAccountId: v.userAccountId, note: v.note?.trim() || null });
                fb.done(tg('access.granted'));
                form.resetFields();
              } catch (e) {
                fb.failed(e);
              }
            }}
          >
            <Form.Item name="userAccountId" label={tg('access.user')} rules={[{ required: true, message: tg('access.userRequired') }]}>
              <UserSelect style={{ width: 280 }} />
            </Form.Item>
            <Form.Item name="note" label={t('field.note')} rules={[{ max: 200 }]}>
              <Input style={{ width: 240 }} />
            </Form.Item>
            <Form.Item>
              <Button type="primary" htmlType="submit" loading={grant.isPending}>
                {tg('access.grant')}
              </Button>
            </Form.Item>
          </Form>
        </Card>
      ) : null}
      <DataTable<AccessEntry>
        rowKey="userAccountId"
        data={access.data?.users}
        isLoading={access.isLoading}
        error={access.error}
        locale={{ emptyText: tg('access.empty') }}
        columns={[
          { title: tg('access.user'), dataIndex: 'userAccountId', render: (id: string) => <UserName id={id} /> },
          { title: t('field.note'), dataIndex: 'note' },
          { title: tg('access.grantedAt'), dataIndex: 'grantedAt', render: (d: string) => formatDateTime(d) },
          ...(canManage
            ? [
                {
                  title: t('field.actions'),
                  key: 'actions',
                  render: (_: unknown, r: AccessEntry) => (
                    <ConfirmButton
                      size="small"
                      danger
                      title={tg('access.revokeConfirm')}
                      onConfirm={async () => {
                        try {
                          await revoke.mutateAsync(r.userAccountId);
                          fb.done(tg('access.revoked'));
                        } catch (e) {
                          fb.failed(e);
                        }
                      }}
                    >
                      {tg('access.revoke')}
                    </ConfirmButton>
                  ),
                },
              ]
            : []),
        ]}
      />
    </div>
  );
}
