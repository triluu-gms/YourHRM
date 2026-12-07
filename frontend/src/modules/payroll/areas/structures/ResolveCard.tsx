import { useState } from 'react';
import { Alert, Button, Card, Col, Form, Row, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { AsOfPicker, ProblemAlert } from '@/shared/components';
import { today } from '@/shared/format';
import { EmployeeSelect, PAY_NS } from '../../common';
import { useResolve } from './queries';
import { STRUCTURES_NS } from './i18n';

/** Which structure applies to an employee on a date (and whether several tie). */
export function ResolveCard() {
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [date, setDate] = useState(today());
  const [params, setParams] = useState<{ employmentId: UUID; date: string } | null>(null);
  const q = useResolve(params);
  const r = q.data;
  return (
    <Card size="small" title={ts('resolve.title')} style={{ marginTop: 24 }}>
      <Typography.Paragraph type="secondary">{ts('resolve.hint')}</Typography.Paragraph>
      <Form layout="inline">
        <Form.Item label={ts('resolve.employee')}>
          <EmployeeSelect aria-label={ts('resolve.employee')} style={{ width: 320 }} value={employmentId} onChange={setEmploymentId} />
        </Form.Item>
        <Form.Item label={tp('common.asOf')}>
          <AsOfPicker value={date} onChange={setDate} />
        </Form.Item>
        <Button type="primary" disabled={!employmentId} loading={q.isFetching} onClick={() => employmentId && setParams({ employmentId, date })}>
          {ts('resolve.run')}
        </Button>
      </Form>
      {q.error ? <ProblemAlert error={q.error} style={{ marginTop: 12 }} /> : null}
      {r ? (
        <Row style={{ marginTop: 12 }}>
          <Col xs={24}>
            {r.structure ? (
              <Alert
                type={r.ambiguous ? 'warning' : 'success'}
                showIcon
                message={
                  <span>
                    {ts('resolve.applies')}{' '}
                    <Link to="/payroll/salary-structures/$structureId" params={{ structureId: r.structure.id }}>
                      {r.structure.code} – {r.structure.name}
                    </Link>
                  </span>
                }
                description={
                  <Space direction="vertical">
                    {r.ambiguous ? <span>{ts('resolve.ambiguous')}</span> : null}
                    {r.matchedCodes.length > 1 ? (
                      <span>
                        {ts('resolve.matched')}: {r.matchedCodes.map((c) => <Tag key={c}>{c}</Tag>)}
                      </span>
                    ) : null}
                  </Space>
                }
              />
            ) : (
              <Alert type="warning" showIcon message={ts('resolve.none')} />
            )}
          </Col>
        </Row>
      ) : null}
    </Card>
  );
}
