import { Card, Col, Descriptions, Empty, Row, Statistic, Table, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatDate, formatMoney, formatNumber, formatRate, localizedName } from '@/shared/format';
import { PAY_NS, runMonth } from '../../common';
import type { PayslipContent, PayslipLine } from './api';
import { PAYSLIPS_NS } from './i18n';

const money = (v: number | null | undefined, ccy?: string) => (v == null ? '' : formatMoney(v, ccy));

/**
 * The payslip document (`pay.payslip/1`) as the employee sees it: header, sections with their lines, totals,
 * year-to-date, leave left and loans. Used by C&B (payslip drawer) and on ESS.
 */
export function PayslipContentView({ content }: { content: PayslipContent | null | undefined }) {
  const { t, i18n } = useTranslation(PAYSLIPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  if (!content) return <Empty description={t('content.none')} />;
  const h = content.header;
  const ccy = h.currencyCode;
  const totals: [string, number][] = [
    ['gross', content.totals.gross],
    ['insurance', content.totals.insurance],
    ['tradeUnion', content.totals.tradeUnion],
    ['pit', content.totals.pit],
    ['deductions', content.totals.deductions],
    ['net', content.totals.net],
  ];
  return (
    <div>
      <Descriptions
        size="small"
        column={{ xs: 1, md: 3 }}
        style={{ marginBottom: 12 }}
        items={[
          { key: 'emp', label: t('field.employee'), children: `${h.employeeNo} – ${h.fullName}` },
          { key: 'month', label: t('field.month'), children: runMonth(h.periodMonth) },
          { key: 'run', label: t('field.run'), children: `${h.runNo} · ${tp(`runType.${h.runType}`, { defaultValue: h.runType })}` },
          { key: 'payDate', label: t('field.payDate'), children: h.payDate ? formatDate(h.payDate) : '' },
          ...(h.paidDays != null ? [{ key: 'days', label: t('field.paidDays'), children: formatNumber(h.paidDays) }] : []),
        ]}
      />
      <Row gutter={[12, 12]} style={{ marginBottom: 12 }}>
        {totals.map(([k, v]) => (
          <Col key={k} xs={12} md={8} xl={4}>
            <Card size="small">
              <Statistic title={t(`totals.${k}`)} value={v} formatter={(x) => money(Number(x), ccy)} />
            </Card>
          </Col>
        ))}
      </Row>
      {content.sections.map((s) => (
        <div key={s.code} style={{ marginBottom: 12 }}>
          <Typography.Title level={5} style={{ marginBottom: 4 }}>
            {localizedName(s, i18n.language)}
          </Typography.Title>
          <Table<PayslipLine>
            size="small"
            pagination={false}
            rowKey={(l, i) => `${l.code}-${l.detail ?? ''}-${l.retroOf ?? ''}-${i}`}
            dataSource={s.lines}
            columns={[
              {
                title: t('field.item'),
                key: 'name',
                render: (_, l) => (
                  <span>
                    {localizedName(l, i18n.language)}
                    {l.detail ? <Typography.Text type="secondary"> · {l.detail}</Typography.Text> : null}
                    {l.retroOf ? <Typography.Text type="secondary"> · {t('content.retroOf', { month: runMonth(l.retroOf) })}</Typography.Text> : null}
                  </span>
                ),
              },
              { title: t('field.quantity'), dataIndex: 'quantity', align: 'right', width: 110, render: (v?: number | null) => (v == null ? '' : formatNumber(v)) },
              { title: t('field.rate'), dataIndex: 'rate', align: 'right', width: 150, render: (_, l) => formatRate(l, ccy) },
              { title: t('field.amount'), dataIndex: 'amount', align: 'right', width: 160, render: (v: number) => money(v, ccy) },
            ]}
            summary={() => (
              <Table.Summary.Row>
                <Table.Summary.Cell index={0} colSpan={3}>
                  <strong>{t('content.sectionTotal')}</strong>
                </Table.Summary.Cell>
                <Table.Summary.Cell index={1} align="right">
                  <strong>{money(s.total, ccy)}</strong>
                </Table.Summary.Cell>
              </Table.Summary.Row>
            )}
          />
        </div>
      ))}
      {content.totals.employerContributions ? (
        <Typography.Paragraph type="secondary">
          {t('content.employer', { amount: money(content.totals.employerContributions, ccy) })}
        </Typography.Paragraph>
      ) : null}
      {content.ytd ? (
        <Descriptions
          size="small"
          bordered
          title={t('content.ytd', { year: content.ytd.taxYear })}
          column={{ xs: 1, md: 3 }}
          style={{ marginBottom: 12 }}
          items={(['gross', 'taxable', 'insurance', 'pit', 'net'] as const).map((k) => ({
            key: k,
            label: t(`ytd.${k}`),
            children: money(content.ytd?.[k], ccy),
          }))}
        />
      ) : null}
      {content.leave.length > 0 ? (
        <>
          <Descriptions
            size="small"
            title={t('content.leave')}
            column={{ xs: 1, md: 3 }}
            style={{ marginBottom: 12 }}
            items={content.leave.map((l) => ({
              key: `${l.leaveTypeCode}-${l.leaveYear}`,
              label: t('content.leaveYear', {
                name:
                  localizedName(l, i18n.language) ||
                  t(`content.leaveType.${l.leaveTypeCode}`, { defaultValue: l.leaveTypeCode }),
                year: l.leaveYear,
              }),
              children: formatNumber(l.remaining),
            }))}
          />
          <Typography.Paragraph type="secondary" style={{ marginTop: -8 }}>
            {t('content.leaveHint')}
          </Typography.Paragraph>
        </>
      ) : null}
      {content.loans.length > 0 ? (
        <>
          <Typography.Title level={5}>{t('content.loans')}</Typography.Title>
          <Table
            size="small"
            pagination={false}
            rowKey="loanNo"
            dataSource={content.loans}
            columns={[
              { title: t('field.loanNo'), dataIndex: 'loanNo' },
              { title: t('field.loanType'), dataIndex: 'loanType', render: (v: string) => t(`loanType.${v}`, { defaultValue: v }) },
              { title: t('field.recovered'), dataIndex: 'recovered', align: 'right', render: (v: number) => money(v, ccy) },
              { title: t('field.outstanding'), dataIndex: 'outstanding', align: 'right', render: (v: number) => money(v, ccy) },
            ]}
          />
        </>
      ) : null}
    </div>
  );
}
