import { useState } from 'react';
import { Button, Card, DatePicker, Descriptions, Form, Input, Radio, Select, Space, Tag, Timeline } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { DataTable, FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { LegalEntityName, OrgUnitName, toIsoDate, type ProfileTabProps } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { TIMELINE_CATEGORIES, type HistoryEntry, type LineView, type SeniorityMode, type TimelineCategory } from './api';
import { useChooseSeniority, useEndLine, useHistory, useLines, useSeniority, useTimeline } from './queries';
import './i18n';

const CATEGORY_COLOR: Partial<Record<TimelineCategory, string>> = {
  HIRE: 'green',
  ASSIGNMENT: 'blue',
  SALARY: 'gold',
  CONTRACT: 'purple',
  SEPARATION: 'red',
  SUSPENSION: 'orange',
};

/** BR-PPL-006: the employee's events, newest first, with effective / entry date and source document. */
export function TimelineTab({ employmentId }: ProfileTabProps) {
  const { t } = useTranslation('people-org');
  const [categories, setCategories] = useState<TimelineCategory[]>([]);
  const query = useTimeline(employmentId, categories);
  return (
    <div>
      <Select<TimelineCategory[]>
        mode="multiple"
        allowClear
        placeholder={t('timeline.filter')}
        value={categories}
        onChange={setCategories}
        style={{ minWidth: 320, marginBottom: 16 }}
        options={TIMELINE_CATEGORIES.map((c) => ({ value: c, label: t(`timeline.categories.${c}`) }))}
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {query.data && query.data.length === 0 ? <div>{t('timeline.empty')}</div> : null}
      <Timeline
        items={(query.data ?? []).map((e) => ({
          key: e.id,
          color: CATEGORY_COLOR[e.category] ?? 'gray',
          children: (
            <div>
              <Space wrap>
                <strong>{formatDate(e.effectiveDate)}</strong>
                <Tag color={CATEGORY_COLOR[e.category]}>{t(`timeline.categories.${e.category}`)}</Tag>
                <span>{t(`events.${e.eventType}`, { ns: 'people', defaultValue: e.eventType.replace('people.', '') })}</span>
                {e.retro ? <Tag color="orange">{t('timeline.retro')}</Tag> : null}
              </Space>
              <div style={{ color: '#888', fontSize: 12 }}>
                {t('timeline.recordedAt')}: {formatDateTime(e.recordedAt)}
                {e.sourceDocumentKind === 'DECISION' && e.sourceDocumentId ? (
                  <>
                    {' · '}
                    <Link to="/people/decisions/$decisionId" params={{ decisionId: e.sourceDocumentId }}>
                      {t('timeline.sourceKinds.DECISION')}
                    </Link>
                  </>
                ) : e.sourceDocumentKind ? (
                  ` · ${t(`timeline.sourceKinds.${e.sourceDocumentKind}`)}`
                ) : null}
              </div>
            </div>
          ),
        }))}
      />
    </div>
  );
}

/** BR-PPL-005: every employment of the person, rehire eligibility, and the seniority choice of this employment. */
export function EmploymentHistoryTab({ employmentId, personId }: ProfileTabProps) {
  const { t } = useTranslation('people-org');
  const history = useHistory(personId);
  const seniority = useSeniority(employmentId);
  const canChoose = usePermission(P.EMPLOYMENT_UPDATE);
  const [choosing, setChoosing] = useState(false);
  const prior = (history.data?.employments ?? []).filter((h) => h.employmentId !== employmentId && h.status === 'TERMINATED');
  return (
    <div>
      {history.data ? (
        <Tag color={history.data.rehireEligible ? 'green' : 'red'} style={{ marginBottom: 12 }}>
          {history.data.rehireEligible ? t('history.eligible') : t('history.notEligible')}
        </Tag>
      ) : null}
      <DataTable<HistoryEntry>
        rowKey="employmentId"
        data={history.data?.employments}
        isLoading={history.isLoading}
        error={history.error}
        columns={[
          { title: t('history.employeeNo'), dataIndex: 'employeeNo' },
          { title: t('common.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          { title: t('history.hireDate'), dataIndex: 'hireDate', render: (v: string) => formatDate(v) },
          { title: t('history.endDate'), dataIndex: 'endDate', render: (v: string | null) => (v ? formatDate(v) : '—') },
          { title: t('common.status'), dataIndex: 'status' },
          { title: t('history.separationReason'), key: 'sep', render: (_, h) => h.separation?.reasonCode ?? '—' },
          {
            title: t('history.lastWorkingDate'),
            key: 'lwd',
            render: (_, h) => (h.separation?.lastWorkingDate ? formatDate(h.separation.lastWorkingDate) : '—'),
          },
        ]}
      />
      <Card
        title={t('history.seniority')}
        style={{ marginTop: 16 }}
        extra={
          canChoose && prior.length ? (
            <Button onClick={() => setChoosing(true)}>{t('history.choose')}</Button>
          ) : null
        }
      >
        {seniority.data ? (
          <Descriptions size="small" column={3}>
            <Descriptions.Item label={t('history.hireDate')}>{formatDate(seniority.data.hireDate)}</Descriptions.Item>
            <Descriptions.Item label={t('history.seniorityDate')}>{formatDate(seniority.data.seniorityDate)}</Descriptions.Item>
            <Descriptions.Item label={t('history.originalHireDate')}>{formatDate(seniority.data.originalHireDate)}</Descriptions.Item>
            <Descriptions.Item label={t('history.recognisedDays')}>{seniority.data.recognisedDays}</Descriptions.Item>
          </Descriptions>
        ) : null}
      </Card>
      <SeniorityDrawer employmentId={employmentId} prior={prior} open={choosing} onClose={() => setChoosing(false)} />
    </div>
  );
}

interface SeniorityValues {
  mode: SeniorityMode;
  seniorityDate?: Dayjs;
  previousEmploymentIds?: UUID[];
  reason: string;
}

function SeniorityDrawer({ employmentId, prior, open, onClose }: { employmentId: UUID; prior: HistoryEntry[]; open: boolean; onClose: () => void }) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const [form] = Form.useForm<SeniorityValues>();
  const mode = Form.useWatch('mode', form);
  const choose = useChooseSeniority(employmentId);
  const submit = async () => {
    let v: SeniorityValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await choose.mutateAsync({
        mode: v.mode,
        seniorityDate: toIsoDate(v.seniorityDate),
        previousEmploymentIds: v.previousEmploymentIds ?? [],
        reason: v.reason.trim(),
      });
      fb.done(t('history.chosen'));
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('history.choose')} onSubmit={() => void submit()} submitting={choose.isPending} error={choose.error} width={460}>
      <Form form={form} layout="vertical" initialValues={{ mode: 'RECOGNISE_PRIOR' }}>
        <Form.Item name="mode" label={t('history.mode')} rules={[{ required: true }]}>
          <Radio.Group
            options={(['NEW', 'RECOGNISE_PRIOR', 'CUSTOM'] as const).map((m) => ({ value: m, label: t(`history.modes.${m}`) }))}
          />
        </Form.Item>
        {mode === 'RECOGNISE_PRIOR' ? (
          <Form.Item name="previousEmploymentIds" label={t('history.title')}>
            <Select mode="multiple" options={prior.map((p) => ({ value: p.employmentId, label: `${p.employeeNo} (${formatDate(p.hireDate)} – ${formatDate(p.endDate)})` }))} />
          </Form.Item>
        ) : null}
        {mode === 'CUSTOM' ? (
          <Form.Item name="seniorityDate" label={t('history.seniorityDate')} rules={[{ required: true }]}>
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, whitespace: true }, { max: 1000 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** BR-PPL-033 / 034: the employee's concurrent positions and secondments; end a line early. */
export function AssignmentLinesTab({ employmentId }: ProfileTabProps) {
  const { t } = useTranslation('people-org');
  const fb = useFeedback();
  const query = useLines(employmentId);
  const end = useEndLine(employmentId);
  const canEnd = usePermission(P.ASSIGNMENT_UPDATE);
  const [ending, setEnding] = useState<LineView | null>(null);
  const [form] = Form.useForm<{ lastDay: Dayjs; reason: string }>();
  const submit = async () => {
    if (!ending) return;
    let v: { lastDay: Dayjs; reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await end.mutateAsync({ key: ending.assignmentKey, lastDay: toIsoDate(v.lastDay)!, reason: v.reason.trim() });
      fb.done(t('lines.ended'));
      form.resetFields();
      setEnding(null);
    } catch (e) {
      fb.failed(e);
    }
  };
  const last = (l: LineView) => l.versions[l.versions.length - 1];
  return (
    <div>
      <DataTable<LineView>
        rowKey="assignmentKey"
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('lines.empty') }}
        columns={[
          { title: '', dataIndex: 'assignmentType', render: (v: LineView['assignmentType']) => <Tag>{t(`lines.types.${v}`)}</Tag> },
          { title: t('common.orgUnit'), key: 'ou', render: (_, l) => <OrgUnitName id={last(l)?.orgUnitId} /> },
          { title: t('lines.host'), dataIndex: 'hostLegalEntityId', render: (id: UUID | null) => (id ? <LegalEntityName id={id} /> : '—') },
          { title: t('lines.paying'), dataIndex: 'payingLegalEntityId', render: (id: UUID | null) => (id ? <LegalEntityName id={id} /> : '—') },
          { title: t('lines.fte'), key: 'fte', render: (_, l) => last(l)?.fte ?? '—' },
          { title: t('common.from'), key: 'from', render: (_, l) => formatDate(l.versions[0]?.validFrom) },
          { title: t('common.to'), key: 'to', render: (_, l) => (last(l)?.validTo ? formatDate(last(l)!.validTo) : '—') },
          {
            title: t('lines.allowance'),
            key: 'allowance',
            render: (_, l) => (l.allowanceVisible ? (l.allowanceAmount ?? '—') : t('lines.hidden')),
          },
          {
            title: t('common.actions'),
            key: 'actions',
            render: (_, l) =>
              canEnd && !last(l)?.validTo ? (
                <Button type="link" size="small" onClick={() => setEnding(l)}>
                  {t('lines.end')}
                </Button>
              ) : null,
          },
        ]}
      />
      <FormDrawer open={ending !== null} onClose={() => setEnding(null)} title={t('lines.endTitle')} onSubmit={() => void submit()} submitting={end.isPending} error={end.error} width={420}>
        <Form form={form} layout="vertical">
          <Form.Item name="lastDay" label={t('lines.lastDay')} rules={[{ required: true }]}>
            <DatePicker style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="reason" label={t('common.reason')} rules={[{ required: true, whitespace: true }, { max: 1000 }]}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
