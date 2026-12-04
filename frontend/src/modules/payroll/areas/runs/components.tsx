import { Card, Col, Row, Statistic, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import { PAY_NS } from '../../common';
import type { Totals } from './api';
import { RUNS_NS } from './i18n';

const RUN_COLOURS: Record<string, string> = {
  DRAFT: 'default',
  CALCULATED: 'blue',
  SUBMITTED: 'gold',
  APPROVED: 'green',
  REJECTED: 'red',
  PAID: 'cyan',
  CLOSED: 'default',
  CANCELLED: 'default',
  UNLOCKED: 'orange',
  REVERSED: 'purple',
};

export function RunStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(PAY_NS);
  return <Tag color={RUN_COLOURS[status] ?? 'default'}>{t(`runStatus.${status}`, { defaultValue: status })}</Tag>;
}

/** "Bonus · Tết bonus". */
export function RunTypeLabel({ runType, subtypeCode }: { runType: string; subtypeCode?: string | null }) {
  const { t: tp } = useTranslation(PAY_NS);
  const { t: tr } = useTranslation(RUNS_NS);
  return (
    <span>
      {tp(`runType.${runType}`, { defaultValue: runType })}
      {subtypeCode ? ` · ${tr(`subtype.${subtypeCode}`, { defaultValue: subtypeCode })}` : ''}
    </span>
  );
}

const EMP_COLOURS: Record<string, string> = { OK: 'green', WARNING: 'gold', EXCEPTION: 'red', ERROR: 'red', EXCLUDED: 'default' };

export function EmployeeStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(RUNS_NS);
  return <Tag color={EMP_COLOURS[status] ?? 'default'}>{t(`employeeStatus.${status}`, { defaultValue: status })}</Tag>;
}

export function SeverityTag({ severity }: { severity: string }) {
  const { t } = useTranslation(RUNS_NS);
  const colour = severity === 'BLOCKING' || severity === 'ERROR' ? 'red' : severity === 'WARNING' ? 'gold' : 'blue';
  return <Tag color={colour}>{t(`severity.${severity}`, { defaultValue: severity })}</Tag>;
}

export const money = (v?: number | null) => (v == null ? null : formatMoney(v));

/** Headcount and the gross-to-net totals of a run. */
export function TotalsCards({ totals }: { totals?: Totals | null }) {
  const { t } = useTranslation(RUNS_NS);
  const items: [string, number | null | undefined, boolean][] = [
    ['headcount', totals?.headcount, false],
    ['gross', totals?.gross, true],
    ['siEmployee', totals?.siEmployee, true],
    ['pit', totals?.pit, true],
    ['net', totals?.net, true],
    ['siEmployer', totals?.siEmployer, true],
    ['employerCost', totals?.employerCost, true],
  ];
  return (
    <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
      {items.map(([key, value, isMoney]) => (
        <Col key={key} xs={12} md={6} xl={3}>
          <Card size="small">
            <Statistic title={t(`totals.${key}`)} value={value ?? '–'} formatter={(v) => (isMoney && typeof v === 'number' ? formatMoney(v) : String(v))} />
          </Card>
        </Col>
      ))}
    </Row>
  );
}
