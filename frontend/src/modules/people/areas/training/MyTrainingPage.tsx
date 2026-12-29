import { Card, Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import type { BondView, EnrolmentView, OpenSession } from './api';
import { useEnrol, useMyBonds, useMyEnrolments, useOpenSessions, useWithdraw } from './queries';
import { TRAINING_NS } from './i18n';

const LIVE = ['PENDING_APPROVAL', 'ENROLLED'];

/** My training (ESS, BR-PPL-100/101): open classes to enrol in, my enrolments, my training commitments. */
export function MyTrainingPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const open = useOpenSessions();
  const enrolments = useMyEnrolments();
  const bonds = useMyBonds();
  const enrol = useEnrol();
  const withdraw = useWithdraw();

  const doEnrol = async (o: OpenSession) => {
    try {
      await enrol.mutateAsync({ sessionId: o.session.id });
      fb.done(tt('mine.enrolled'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const doWithdraw = async (x: EnrolmentView) => {
    try {
      await withdraw.mutateAsync(x.id);
      fb.done(tt('mine.withdrawn'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={tt('mine.title')} />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card title={tt('mine.openTitle')}>
          <DataTable<OpenSession>
            data={open.data}
            isLoading={open.isLoading}
            error={open.error}
            rowKey={(o) => o.session.id}
            locale={{ emptyText: tt('mine.openEmpty') }}
            columns={[
              { title: tt('sessions.titleField'), key: 'title', render: (_, o) => o.session.title },
              { title: tt('sessions.course'), key: 'course', render: (_, o) => o.session.courseName },
              {
                title: tt('sessions.dates'),
                key: 'dates',
                render: (_, o) => `${formatDate(o.session.startDate)} – ${formatDate(o.session.endDate)}`,
              },
              {
                title: t('field.actions'),
                key: 'actions',
                render: (_, o) =>
                  o.myStatus ? (
                    <Tag>{tt(`statuses.${o.myStatus}`, { defaultValue: o.myStatus })}</Tag>
                  ) : (
                    <ConfirmButton type="link" size="small" title={tt('mine.enrolConfirm')} onConfirm={() => doEnrol(o)}>
                      {tt('mine.enrol')}
                    </ConfirmButton>
                  ),
              },
            ]}
          />
        </Card>
        <Card title={tt('mine.enrolmentsTitle')}>
          <DataTable<EnrolmentView>
            data={enrolments.data}
            isLoading={enrolments.isLoading}
            error={enrolments.error}
            locale={{ emptyText: tt('mine.enrolmentsEmpty') }}
            columns={[
              { title: tt('sessions.titleField'), dataIndex: 'sessionTitle' },
              { title: tt('sessions.dates'), key: 'dates', render: (_, x) => `${formatDate(x.startDate)} – ${formatDate(x.endDate)}` },
              { title: tt('sessions.status'), dataIndex: 'status', render: (v: string) => <Tag>{tt(`statuses.${v}`, { defaultValue: v })}</Tag> },
              { title: tt('mine.attendance'), dataIndex: 'attendancePct', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
              { title: tt('mine.result'), dataIndex: 'resultCode', render: (v: string | null) => v ?? '—' },
              {
                title: t('field.actions'),
                key: 'actions',
                render: (_, x) =>
                  LIVE.includes(x.status) ? (
                    <ConfirmButton type="link" size="small" danger title={tt('mine.withdraw')} onConfirm={() => doWithdraw(x)}>
                      {tt('mine.withdraw')}
                    </ConfirmButton>
                  ) : null,
              },
            ]}
          />
        </Card>
        <Card title={tt('mine.bondsTitle')}>
          <DataTable<BondView>
            data={bonds.data}
            isLoading={bonds.isLoading}
            error={bonds.error}
            locale={{ emptyText: tt('mine.bondsEmpty') }}
            columns={[
              { title: tt('sessions.titleField'), dataIndex: 'title' },
              { title: tt('sessions.cost'), key: 'cost', align: 'right', render: (_, b) => formatMoney(b.trainingCostAmount, b.currencyCode) },
              {
                title: tt('mine.commitment'),
                key: 'commitment',
                render: (_, b) => `${formatDate(b.commitmentStart)} – ${formatDate(b.commitmentEnd)}`,
              },
              { title: tt('sessions.status'), dataIndex: 'status', render: (v: string) => <Tag>{tt(`statuses.${v}`, { defaultValue: v })}</Tag> },
              {
                title: tt('mine.refund'),
                key: 'refund',
                align: 'right',
                render: (_, b) => (b.refundAmount == null ? '—' : formatMoney(b.refundAmount, b.currencyCode)),
              },
            ]}
          />
        </Card>
      </Space>
    </div>
  );
}
