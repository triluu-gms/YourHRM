import { useEffect } from 'react';
import { Alert, Button, Card, Divider, Form, Input, InputNumber, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { applyFieldErrors } from '../../common';
import type { PeerGoal, PeerReviewItem } from './api';
import { useMyPeerReview, useMyPeerReviews, useSavePeerReview } from './queries';
import { APPRAISAL_NS } from './i18n';

/** The peer reviews asked of me (ESS, PPL-P2C-06). */
export function MyPeerReviewsPage() {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const q = useMyPeerReviews();
  return (
    <div>
      <PageHeader title={ta('peer.title')} subTitle={ta('peer.intro')} />
      <DataTable<PeerReviewItem>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowKey="reviewId"
        locale={{ emptyText: ta('peer.empty') }}
        columns={[
          {
            title: ta('team.employee'),
            key: 'employee',
            render: (_, r) => (
              <Link to="/people/me/peer-reviews/$reviewId" params={{ reviewId: r.reviewId }}>
                {`${r.employeeNo} – ${r.employeeName}`}
              </Link>
            ),
          },
          { title: ta('mine.cycle'), dataIndex: 'cycleCode', render: (v: string | null) => v ?? '—' },
          { title: ta('peer.periodEnd'), dataIndex: 'periodEnd', render: (v: string) => formatDate(v) },
          {
            title: ta('peer.status'),
            dataIndex: 'status',
            render: (v: string) => <Tag color={v === 'SUBMITTED' ? 'green' : undefined}>{ta(`reviewStatuses.${v}`, { defaultValue: v })}</Tag>,
          },
        ]}
      />
    </div>
  );
}

interface PeerForm {
  goalScores?: Record<string, number | null>;
  competencyScores?: Record<string, number | null>;
  comment?: string;
}

const clean = (m?: Record<string, number | null>) =>
  Object.fromEntries(Object.entries(m ?? {}).filter(([, v]) => v !== null && v !== undefined)) as Record<string, number>;

/**
 * One peer review (ESS, PPL-P2C-06): who is appraised, the cycle, the form and the approved goals – never progress,
 * other reviews or scores – and the peer's own scores and comment (draft, then submit). Anonymous to the appraisee;
 * reference only for the manager, never part of the final score.
 */
export function MyPeerReviewPage({ reviewId }: { reviewId: UUID }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const q = useMyPeerReview(reviewId);
  const save = useSavePeerReview();
  const [form] = Form.useForm<PeerForm>();
  const d = q.data;

  useEffect(() => {
    if (!d) return;
    form.setFieldsValue({ goalScores: d.review.goalScores ?? {}, competencyScores: d.review.competencyScores ?? {}, comment: d.review.comment ?? undefined });
  }, [d, form]);

  if (q.error) return <ProblemAlert error={q.error} />;
  if (!d) return null;
  const tpl = d.template;
  const max = tpl.scoreMax ?? 5;
  const scored = d.goals.filter((g) => g.goalKind !== 'KEY_RESULT');
  const submitted = d.review.status === 'SUBMITTED';
  const open = !submitted && !['CALIBRATION', 'FINALISED', 'CANCELLED'].includes(d.appraisalStatus);
  const req = [{ required: true, message: ta('cycles.required') }];

  const send = async (submit: boolean) => {
    const v = submit ? await form.validateFields().catch(() => null) : form.getFieldsValue();
    if (!v) return;
    try {
      await save.mutateAsync({
        appraisalId: d.appraisalId,
        submit,
        body: { goalScores: clean(v.goalScores), competencyScores: clean(v.competencyScores), recommendation: null, comment: v.comment?.trim() || null, version: d.review.version },
      });
      fb.done(submit ? ta('review.submitted') : ta('review.saved'));
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={`${ta('peer.reviewOf')} ${d.employeeName}`} subTitle={d.cycleName ?? d.cycleCode ?? undefined} breadcrumb={[{ label: ta('peer.title'), to: '/people/me/peer-reviews' }, { label: d.employeeNo }]} />
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={ta('peer.anonymous')} />
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: ta('team.employeeNo'), value: d.employeeNo },
          { label: ta('peer.jobTitle'), value: d.jobTitle, hideEmpty: true },
          { label: ta('peer.orgUnit'), value: d.orgUnit, hideEmpty: true },
          { label: ta('cycles.period'), value: `${formatDate(d.periodStart)} – ${formatDate(d.periodEnd)}` },
          { label: ta('peer.selfReviewDue'), value: d.selfReviewDue ? formatDate(d.selfReviewDue) : null, hideEmpty: true },
          { label: ta('peer.managerReviewDue'), value: d.managerReviewDue ? formatDate(d.managerReviewDue) : null, hideEmpty: true },
          { label: ta('cycles.template'), value: `${tpl.code} – ${tpl.name}` },
        ]}
      />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card size="small" title={ta('detail.goals')}>
          <DataTable<PeerGoal>
            data={d.goals}
            locale={{ emptyText: ta('peer.noGoals') }}
            columns={[
              { title: ta('goals.kind'), dataIndex: 'goalKind', render: (v: string) => ta(`goalKinds.${v}`, { defaultValue: v }) },
              { title: ta('goals.title'), dataIndex: 'title', render: (v: string, g) => (g.goalKind === 'KEY_RESULT' && g.parentGoalId ? `↳ ${v}` : v) },
              { title: t('field.description'), dataIndex: 'description', render: (v: string | null) => v ?? '—' },
              { title: ta('goals.target'), key: 'target', align: 'right', render: (_, g) => (g.targetValue == null ? '—' : `${g.targetValue} ${g.unit ?? ''}`) },
              { title: ta('goals.weight'), dataIndex: 'weight', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
            ]}
          />
        </Card>
        <Card
          size="small"
          title={ta('peer.yourReview')}
          extra={<Tag color={submitted ? 'green' : 'default'}>{ta(`reviewStatuses.${d.review.status}`, { defaultValue: d.review.status })}</Tag>}
        >
          {!open && !submitted && <Typography.Paragraph type="secondary">{ta('peer.closed')}</Typography.Paragraph>}
          {submitted && d.review.submittedAt && <Typography.Paragraph type="secondary">{ta('review.submittedAt')}: {formatDateTime(d.review.submittedAt)}</Typography.Paragraph>}
          <Form form={form} layout="vertical" disabled={!open}>
            {(tpl.goalWeight ?? 0) > 0 && scored.length > 0 && (
              <>
                <Divider orientation="left" plain>
                  {ta('review.goalScores', { weight: tpl.goalWeight })}
                </Divider>
                {scored.map((g) => (
                  <Form.Item key={g.id} name={['goalScores', g.id]} label={g.title} rules={req}>
                    <InputNumber aria-label={g.title} min={0} max={max} step={0.5} addonAfter={`/ ${max}`} />
                  </Form.Item>
                ))}
              </>
            )}
            {(tpl.competencyWeight ?? 0) > 0 && (tpl.competencies ?? []).length > 0 && (
              <>
                <Divider orientation="left" plain>
                  {ta('review.competencyScores', { weight: tpl.competencyWeight })}
                </Divider>
                {(tpl.competencies ?? []).map((c) => (
                  <Form.Item key={c.code} name={['competencyScores', c.code]} label={c.name} rules={req}>
                    <InputNumber aria-label={c.name} min={0} max={max} step={0.5} addonAfter={`/ ${max}`} />
                  </Form.Item>
                ))}
              </>
            )}
            <Form.Item name="comment" label={t('field.comment')}>
              <Input.TextArea rows={3} />
            </Form.Item>
            {open && (
              <Space>
                <Button loading={save.isPending} onClick={() => void send(false)}>
                  {ta('review.saveDraft')}
                </Button>
                <ConfirmButton type="primary" loading={save.isPending} title={ta('review.submitConfirm')} onConfirm={() => send(true)}>
                  {ta('review.submit')}
                </ConfirmButton>
              </Space>
            )}
          </Form>
        </Card>
      </Space>
    </div>
  );
}
