import { useEffect, useState } from 'react';
import { Alert, Button, Card, Form, Input, InputNumber, Popconfirm, Result, Select, Skeleton, Space, Table, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { useMe } from '@/shared/auth';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { RECOMMENDATIONS, type InterviewView, type Rating, type Recommendation, type ScorecardInput } from './api';
import { InterviewWhen, NS, StatusTag } from './components';
import { useMyInterview, useMyInterviews, useMyScorecards, useScorecardActions } from './queries';

/** Interviews the current user sits on the panel of (P13: the interviewer's task list). */
export function MyInterviewsPage() {
  const { t } = useTranslation(NS);
  const q = useMyInterviews();
  return (
    <>
      <PageHeader title={t('my.title')} subTitle={t('my.subTitle')} />
      <DataTable<InterviewView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          {
            title: t('field.candidate'),
            dataIndex: 'candidateName',
            render: (v: string, r) => (
              <Link to="/recruitment/my-interviews/$interviewId" params={{ interviewId: r.id }}>
                {v}
              </Link>
            ),
          },
          { title: t('field.opening'), dataIndex: 'openingTitle' },
          { title: t('field.round'), dataIndex: 'roundNo', width: 70 },
          { title: t('field.type'), dataIndex: 'interviewType', render: (v: string) => t(`type.${v}`) },
          { title: t('field.start'), key: 'start', render: (_: unknown, r) => <InterviewWhen interview={r} /> },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
        ]}
      />
    </>
  );
}

interface ScorecardForm {
  ratings: Rating[];
  overallRecommendation?: Recommendation;
  comment?: string;
}

/**
 * One of my interviews: details, my answer to the invitation, my scorecard (draft / submit, read-only once
 * submitted, BR-REC-036) and the panel's scorecards, blind until mine is submitted.
 */
export function MyInterviewPage({ interviewId }: { interviewId: UUID }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const me = useMe();
  const q = useMyInterview(interviewId);
  const cards = useMyScorecards(interviewId);
  const actions = useScorecardActions(interviewId);
  const [form] = Form.useForm<ScorecardForm>();
  const [error, setError] = useState<unknown>(null);

  const mine = cards.data?.scorecards.find((s) => s.mine);
  useEffect(() => {
    if (mine) {
      form.setFieldsValue({
        ratings: mine.ratings,
        overallRecommendation: mine.overallRecommendation ?? undefined,
        comment: mine.comment ?? undefined,
      });
    }
  }, [mine, form]);

  const i = q.data;
  if (q.isLoading) return <Skeleton active />;
  if (q.error || !i) {
    return <Result status="404" title={t('my.notFound')} extra={q.error ? <ProblemAlert error={q.error} /> : null} />;
  }
  const myPanel = i.panel.find((p) => p.userAccountId === me.user.id);
  const observer = myPanel?.panelRole === 'OBSERVER';
  const submitted = mine?.status === 'SUBMITTED';

  const input = (v: ScorecardForm): ScorecardInput => ({
    ratings: (v.ratings ?? []).filter((r) => r && r.criterion),
    overallRecommendation: v.overallRecommendation ?? null,
    comment: v.comment ?? null,
  });
  const run = async (submit: boolean) => {
    const v = form.getFieldsValue(true) as ScorecardForm;
    setError(null);
    try {
      if (submit) {
        await actions.submit.mutateAsync(input(v));
        fb.done(t('my.submitted'));
      } else {
        await actions.save.mutateAsync(input(v));
        fb.done(t('my.saved'));
      }
    } catch (e) {
      setError(e);
    }
  };

  return (
    <>
      <PageHeader
        title={`${t('my.detailTitle')}: ${i.candidateName}`}
        subTitle={i.openingTitle}
        extra={
          myPanel && myPanel.responseStatus === 'PENDING' && i.status === 'SCHEDULED' ? (
            <Space>
              <Button onClick={() => actions.respond.mutateAsync('ACCEPTED').catch(fb.failed)}>{t('my.accept')}</Button>
              <Button danger onClick={() => actions.respond.mutateAsync('DECLINED').catch(fb.failed)}>
                {t('my.decline')}
              </Button>
            </Space>
          ) : null
        }
      />
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <DescriptionList
          items={[
            { label: t('field.round'), value: i.roundNo },
            { label: t('field.type'), value: t(`type.${i.interviewType}`) },
            { label: t('field.status'), value: <StatusTag status={i.status} /> },
            { label: t('field.start'), value: formatDateTime(i.scheduledStartAt) },
            { label: t('field.end'), value: formatDateTime(i.scheduledEndAt) },
            { label: t('field.location'), value: i.locationText },
            { label: t('field.meetingUrl'), value: i.meetingUrl ? <a href={i.meetingUrl}>{i.meetingUrl}</a> : null },
            { label: t('field.scorecardDue'), value: formatDateTime(i.scorecardDueAt) },
            {
              label: t('field.panel'),
              span: 3,
              value: i.panel.map((p) => `${p.displayName ?? ''} (${t(`role.${p.panelRole}`)})`).join(', '),
            },
          ]}
        />
        <Card title={t('my.scorecard')} size="small">
          {observer ? (
            <Alert type="info" showIcon message={t('my.observer')} />
          ) : (
            <Form form={form} layout="vertical" disabled={submitted} initialValues={{ ratings: [{ criterion: '', rating: null }] }}>
              {submitted ? <Alert type="success" showIcon message={t('my.readOnly')} style={{ marginBottom: 12 }} /> : null}
              <Form.List name="ratings">
                {(fields, { add, remove }) => (
                  <>
                    {fields.map((f) => (
                      <Space key={f.key} align="baseline" wrap>
                        <Form.Item name={[f.name, 'criterion']} label={t('field.criterion')}>
                          <Input style={{ width: 220 }} />
                        </Form.Item>
                        <Form.Item name={[f.name, 'rating']} label={t('field.rating')}>
                          <InputNumber min={1} max={5} />
                        </Form.Item>
                        <Form.Item name={[f.name, 'note']} label={t('field.note')}>
                          <Input style={{ width: 260 }} />
                        </Form.Item>
                        {!submitted ? <Button onClick={() => remove(f.name)}>−</Button> : null}
                      </Space>
                    ))}
                    {!submitted ? <Button onClick={() => add({ criterion: '', rating: null })}>{t('my.addCriterion')}</Button> : null}
                  </>
                )}
              </Form.List>
              <Form.Item name="overallRecommendation" label={t('field.recommendation')} style={{ marginTop: 12 }}>
                <Select
                  allowClear
                  style={{ maxWidth: 260 }}
                  options={RECOMMENDATIONS.map((r) => ({ value: r, label: t(`recommendation.${r}`) }))}
                />
              </Form.Item>
              <Form.Item name="comment" label={t('field.comment')}>
                <Input.TextArea rows={3} maxLength={4000} />
              </Form.Item>
              {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
              {!submitted ? (
                <Space>
                  <Button onClick={() => run(false)} loading={actions.save.isPending}>
                    {t('my.save')}
                  </Button>
                  <Popconfirm title={t('my.submitConfirm')} onConfirm={() => run(true)}>
                    <Button type="primary" loading={actions.submit.isPending}>
                      {t('my.submit')}
                    </Button>
                  </Popconfirm>
                </Space>
              ) : null}
            </Form>
          )}
        </Card>
        <Card title={t('my.others')} size="small">
          {cards.data?.blind && cards.data.hiddenCount > 0 ? (
            <Alert type="info" showIcon message={t('my.blind', { count: cards.data.hiddenCount })} style={{ marginBottom: 12 }} />
          ) : null}
          {cards.data && cards.data.pending.length > 0 ? (
            <Typography.Paragraph type="secondary">{t('my.pending', { names: cards.data.pending.join(', ') })}</Typography.Paragraph>
          ) : null}
          <Table
            size="small"
            rowKey="id"
            pagination={false}
            dataSource={(cards.data?.scorecards ?? []).filter((s) => !s.mine)}
            columns={[
              { title: t('field.panel'), dataIndex: 'displayName' },
              {
                title: t('field.recommendation'),
                dataIndex: 'overallRecommendation',
                render: (v: string | null) => (v ? t(`recommendation.${v}`) : '—'),
              },
              { title: t('field.comment'), dataIndex: 'comment' },
              { title: t('field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
            ]}
          />
        </Card>
      </Space>
    </>
  );
}
