import { useState } from 'react';
import { Alert, Button, Card, Empty, Input, InputNumber, Space, Tag, Typography } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import type { HolidayCalendar, LunarDraft, LunarDraftLine } from './api';
import { useDecideLunarDraft, useGenerateLunarDraft, useLunarDrafts } from './queries';
import { lunarLabel, useName } from './helpers';
import { CALENDARS_NS } from './i18n';

const STATUS_COLOURS: Record<string, string> = { DRAFT: 'gold', APPLIED: 'green', DISCARDED: 'default' };

/**
 * Lunar holidays (ATT-002): computes Tết and the Hùng Kings day of a year (VN lunar calendar, UTC+7) into a DRAFT for
 * review. Nothing reaches the calendar, nor processing, until the draft is applied; the draft is a computation, not
 * the government's released holiday notice ([verify-legal]).
 */
export function LunarDraftsTab({ calendar }: { calendar: HolidayCalendar }) {
  const { t: tc } = useTranslation(CALENDARS_NS);
  const fb = useFeedback();
  const drafts = useLunarDrafts(calendar.id);
  const generate = useGenerateLunarDraft(calendar.id);
  const [year, setYear] = useState<number | null>(dayjs().year() + 1);
  const [before, setBefore] = useState<number | null>(1);

  const submit = async () => {
    if (!year) return;
    try {
      const d = await generate.mutateAsync({ year, tetDaysBefore: before });
      fb.done(tc('lunar.generated', { year: d.year }));
    } catch {
      // shown below
    }
  };

  const list = drafts.data ?? [];
  return (
    <div>
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={tc('lunar.notice')} />
      <PermissionGate anyOf={P.HOLIDAY_CALENDAR_UPDATE}>
        <Space wrap style={{ marginBottom: 12 }}>
          <Typography.Text>{tc('calendar.field.year')}</Typography.Text>
          <InputNumber<number> aria-label={tc('lunar.year')} min={2000} max={2100} value={year} onChange={setYear} />
          <Typography.Text>{tc('lunar.tetDaysBefore')}</Typography.Text>
          <InputNumber<number> aria-label={tc('lunar.tetDaysBefore')} min={0} max={4} value={before} onChange={setBefore} />
          <Button type="primary" disabled={!year} loading={generate.isPending} onClick={() => void submit()}>
            {tc('lunar.generate')}
          </Button>
        </Space>
      </PermissionGate>
      {generate.error ? <ProblemAlert error={generate.error} style={{ marginBottom: 12 }} /> : null}
      {drafts.error ? <ProblemAlert error={drafts.error} /> : null}
      {!drafts.isLoading && list.length === 0 ? <Empty description={tc('lunar.empty')} /> : null}
      {list.map((d) => (
        <DraftCard key={d.id} calendar={calendar} draft={d} />
      ))}
    </div>
  );
}

function DraftCard({ calendar, draft }: { calendar: HolidayCalendar; draft: LunarDraft }) {
  const { t, i18n } = useTranslation();
  const { t: tc } = useTranslation(CALENDARS_NS);
  const name = useName();
  const fb = useFeedback();
  const canUpdate = usePermission(P.HOLIDAY_CALENDAR_UPDATE);
  const decide = useDecideLunarDraft(calendar.id);
  const [note, setNote] = useState('');
  const open = draft.status === 'DRAFT';
  const toAdd = draft.lines.filter((l) => !l.existing).length;

  const act = async (apply: boolean) => {
    try {
      const r = await decide.mutateAsync({ draftId: draft.id, version: draft.version, note: note.trim() || null, apply });
      fb.done('added' in r ? tc('lunar.applied', { added: r.added.length, skipped: r.skipped.length }) : tc('lunar.discarded'));
    } catch {
      // shown in the card
    }
  };

  return (
    <Card
      size="small"
      style={{ marginBottom: 12 }}
      title={
        <Space>
          {tc('lunar.draftTitle', { year: draft.year })}
          <Tag color={STATUS_COLOURS[draft.status]}>{tc(`lunar.status.${draft.status}`)}</Tag>
        </Space>
      }
      extra={
        <Typography.Text type="secondary">
          {draft.decidedAt ? tc('lunar.decidedAt', { at: formatDateTime(draft.decidedAt) }) : formatDateTime(draft.createdAt)}
        </Typography.Text>
      }
    >
      <Typography.Paragraph type="secondary">{i18n.language?.startsWith('en') ? draft.noticeEn : draft.noticeVi}</Typography.Paragraph>
      {decide.error ? <ProblemAlert error={decide.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<LunarDraftLine>
        rowKey="holidayDate"
        data={draft.lines}
        isLoading={false}
        columns={[
          { title: tc('date.field.holidayDate'), dataIndex: 'holidayDate', render: (d: string) => formatDate(d) },
          { title: tc('date.field.weekday'), key: 'weekday', render: (_, l) => dayjs(l.holidayDate).format('dddd') },
          { title: tc('date.field.lunar'), key: 'lunar', render: (_, l) => lunarLabel(l, tc('date.field.lunarLeapMonth')) },
          { title: t('field.name'), key: 'name', render: (_, l) => name(l) },
          { title: tc('date.field.holidayCode'), dataIndex: 'holidayCode', render: (c: string) => <code>{c}</code> },
          {
            title: tc('lunar.inCalendar'),
            dataIndex: 'existing',
            render: (e: boolean) => (e ? <Tag>{tc('lunar.existing')}</Tag> : open ? <Tag color="blue">{tc('lunar.new')}</Tag> : null),
          },
        ]}
      />
      {open && canUpdate ? (
        <Space wrap style={{ marginTop: 12 }}>
          <Input
            aria-label={tc('lunar.note')}
            placeholder={tc('lunar.note')}
            maxLength={1000}
            style={{ width: 360 }}
            value={note}
            onChange={(e) => setNote(e.target.value)}
          />
          <ConfirmButton
            type="primary"
            loading={decide.isPending}
            title={tc('lunar.applyConfirm', { count: toAdd })}
            onConfirm={() => act(true)}
          >
            {tc('lunar.apply', { count: toAdd })}
          </ConfirmButton>
          <ConfirmButton loading={decide.isPending} title={tc('lunar.discardConfirm')} onConfirm={() => act(false)}>
            {tc('lunar.discard')}
          </ConfirmButton>
        </Space>
      ) : draft.decisionNote ? (
        <Typography.Paragraph style={{ marginTop: 12 }}>{draft.decisionNote}</Typography.Paragraph>
      ) : null}
    </Card>
  );
}
