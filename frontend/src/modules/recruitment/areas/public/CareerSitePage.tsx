import { useState } from 'react';
import { Alert, Card, Empty, Input, List, Skeleton, Space, Tag, Typography } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { formatDate } from '@/shared/format';
import { careerApi, type JobSummary } from './api';
import { PUBLIC_NS } from './i18n';
import { isEn, PublicFrame, useErrorText } from './components';

export function jobTitle(job: Pick<JobSummary, 'titleVi' | 'titleEn'>, lang: string) {
  return isEn(lang) && job.titleEn ? job.titleEn : job.titleVi;
}

/**
 * Public career site, list of published jobs (BR-REC-014, NFR-REC-002): no login, search by text (accent-insensitive
 * on the server, NFR-REC-010), mobile-first single column.
 */
export function CareerSitePage() {
  const { t, i18n } = useTranslation(PUBLIC_NS);
  const errorText = useErrorText();
  const [q, setQ] = useState('');
  const jobs = useQuery({ queryKey: ['rec-public', 'jobs', q], queryFn: () => careerApi.jobs({ q }), retry: false });

  return (
    <PublicFrame title={t('site.title')}>
      <Typography.Title level={1} style={{ fontSize: 28 }}>
        {t('site.title')}
      </Typography.Title>
      <Typography.Paragraph type="secondary">{t('site.subtitle')}</Typography.Paragraph>
      <Input.Search
        aria-label={t('site.search')}
        placeholder={t('site.search')}
        allowClear
        enterButton
        size="large"
        onSearch={(v) => setQ(v.trim())}
        style={{ marginBottom: 16 }}
      />
      {jobs.error ? <Alert type="error" showIcon message={errorText(jobs.error)} /> : null}
      {jobs.isLoading ? (
        <Skeleton active />
      ) : jobs.data && jobs.data.length === 0 ? (
        <Empty description={t('site.empty')} />
      ) : jobs.data ? (
        <>
          <Typography.Text type="secondary">{t('site.count', { count: jobs.data.length })}</Typography.Text>
          <List
            itemLayout="vertical"
            dataSource={jobs.data}
            renderItem={(job) => (
              <List.Item key={job.id}>
                <Card size="small">
                  <Typography.Title level={2} style={{ fontSize: 18, margin: 0 }}>
                    <Link to="/careers/jobs/$jobId" params={{ jobId: job.id }}>
                      {jobTitle(job, i18n.language)}
                    </Link>
                  </Typography.Title>
                  <Space wrap size={[8, 4]} style={{ marginTop: 8 }}>
                    {job.locationName ? <Tag>{job.locationName}</Tag> : null}
                    {job.orgUnitName ? <Tag>{job.orgUnitName}</Tag> : null}
                    {job.jobLevelCode ? <Tag>{job.jobLevelCode}</Tag> : null}
                    {job.salaryText ? <Tag color="green">{job.salaryText}</Tag> : null}
                    <Typography.Text type="secondary">{t('site.vacancies', { count: job.vacancies })}</Typography.Text>
                    {job.validThrough ? (
                      <Typography.Text type="secondary">{t('site.validThrough', { date: formatDate(job.validThrough) })}</Typography.Text>
                    ) : null}
                  </Space>
                </Card>
              </List.Item>
            )}
          />
        </>
      ) : null}
    </PublicFrame>
  );
}
