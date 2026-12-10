import { Card, Col, Row, Statistic, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { TFunction } from 'i18next';
import { formatMoney } from '@/shared/format';
import { PAY_NS } from '../../common';
import type { Totals } from './api';
import { RUNS_NS } from './i18n';
import { INSURANCE_NS } from '../insurance/i18n';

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

/** Run checks use BLOCK / WARN (`RunChecks`), the kernel ERROR / WARNING (FE-BUG-010/011). */
export function SeverityTag({ severity }: { severity: string }) {
  const { t } = useTranslation(RUNS_NS);
  const colour =
    severity === 'BLOCK' || severity === 'BLOCKING' || severity === 'ERROR' ? 'red' : severity === 'WARN' || severity === 'WARNING' ? 'gold' : 'blue';
  return <Tag color={colour}>{t(`severity.${severity}`, { defaultValue: severity })}</Tag>;
}

/**
 * An exception of the run report in the UI language (FE-BUG-010): translated by its code (`CALCULATION_ERROR:x`,
 * `formula-error:BONUS` → the part before ':'), the percentage of NET_BELOW_PCT / VARIANCE_ABOVE_THRESHOLD taken
 * from the server text; the server's English text only when the code is unknown.
 */
export function exceptionText(t: TFunction, code: string, message?: string | null): string {
  const key = code.includes(':') ? code.slice(0, code.indexOf(':')) : code;
  const pct = message?.match(/(-?\d+(?:[.,]\d+)?)\s*%/)?.[1];
  return t(`exceptionCode.${key}`, { pct: pct ?? '', defaultValue: message || code });
}

export function ExceptionMessage({ code, message }: { code: string; message?: string | null }) {
  const { t } = useTranslation(RUNS_NS);
  return <>{exceptionText(t, code, message)}</>;
}

/** A pay component: the code, then its name unless the name is only the code again (FE-BUG-019); dim for INFORMATION. */
/** A result line's component by its name; the code (BASE_SALARY, SI_EE…) stays in the tooltip for support. */
export function ComponentLabel({ code, name, information }: { code: string; name?: string | null; information?: boolean }) {
  const { t } = useTranslation(RUNS_NS);
  return (
    <span style={information ? { opacity: 0.7, fontStyle: 'italic' } : undefined} title={code}>
      {name && name !== code ? name : <code>{code}</code>}
      {information ? (
        <Tag style={{ marginLeft: 6 }} bordered={false}>
          {t('field.information')}
        </Tag>
      ) : null}
    </span>
  );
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

/** Insurance type / contribution status of a result line (SI, EXEMPT…), labelled as on the SI pages. */
export function useContributionLabels() {
  const { t } = useTranslation(INSURANCE_NS);
  return {
    type: (c: string) => t(`siType.${c}`, { defaultValue: c }),
    status: (c: string) => t(`siStatus.${c}`, { defaultValue: c }),
  };
}

/** Short name of an exception code (`BANK_MISSING` → "Thiếu tài khoản ngân hàng"), else its translated message. */
export function exceptionName(t: TFunction, code: string, message?: string | null): string {
  const key = code.includes(':') ? code.slice(0, code.indexOf(':')) : code;
  return t(`exceptionName.${key}`, { defaultValue: exceptionText(t, code, message) });
}

/**
 * The kernel's `detail` of a result line in words: the insurance type of a contribution (SI, HI…), the PIT method
 * (PROGRESSIVE, FLAT_10…), the overtime category (OT-WD…), the deduction order type… Free text stays as it is.
 */
export function useLineDetail() {
  const { t } = useTranslation(RUNS_NS);
  const { t: ti } = useTranslation(INSURANCE_NS);
  return (detail: string | null | undefined): string | null => {
    if (!detail) return null;
    for (const key of [`lineDetail.${detail}`, `sim.methods.${detail}`]) {
      const v = t(key, { defaultValue: '' });
      if (v) return v;
    }
    return ti(`siType.${detail}`, { defaultValue: detail });
  };
}
