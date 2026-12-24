import { useMemo, useState, type CSSProperties } from 'react';
import { Button, Card, Empty, Input, Space, Switch, Tag, Typography } from 'antd';
import { PrinterOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { AsOfPicker, PageHeader, ProblemAlert } from '@/shared/components';
import { today } from '@/shared/format';
import { formatFte, OrgUnitTreeSelect } from '../../positions/widgets';
import type { OrgChartPosition, OrgChartUnit } from './api';
import { useOrgChart } from './queries';
import { REORG_NS } from './i18n';

interface Node {
  unit: OrgChartUnit;
  children: Node[];
  positions: OrgChartPosition[];
}

/** Builds the forest; a unit whose parent is outside the (scoped) result becomes a root. */
export function buildChart(units: OrgChartUnit[], positions: OrgChartPosition[]): Node[] {
  const nodes = new Map<UUID, Node>(units.map((u) => [u.id, { unit: u, children: [], positions: [] }]));
  for (const p of positions) nodes.get(p.orgUnitId)?.positions.push(p);
  const roots: Node[] = [];
  for (const n of nodes.values()) {
    const parent = n.unit.parentId ? nodes.get(n.unit.parentId) : undefined;
    if (parent && parent !== n) parent.children.push(n);
    else roots.push(n);
  }
  const sort = (list: Node[]) => {
    list.sort((a, b) => a.unit.code.localeCompare(b.unit.code));
    list.forEach((n) => sort(n.children));
  };
  sort(roots);
  return roots;
}

/** True when the unit, one of its people or one of its descendants matches the search. */
function matches(n: Node, q: string): boolean {
  if (!q) return true;
  const hit = (s?: string | null) => !!s && s.toLowerCase().includes(q);
  return (
    hit(n.unit.code) ||
    hit(n.unit.name) ||
    hit(n.unit.managerName) ||
    n.positions.some((p) => hit(p.code) || hit(p.title) || p.holders.some((h) => hit(h.displayName) || hit(h.employeeNo))) ||
    n.children.some((c) => matches(c, q))
  );
}

const box: CSSProperties = {
  border: '1px solid #d9d9d9',
  borderRadius: 6,
  padding: '8px 12px',
  background: '#fff',
  minWidth: 220,
  breakInside: 'avoid',
};

/**
 * Interactive org chart (BR-CORE-016): the tree as of a date from a chosen root, with manager, position counts, FTE
 * filled / budget, vacancies and requisitions in progress; optionally every position with its holders. Units
 * collapse and expand; the search keeps the matching branches; the browser's print dialog exports PDF.
 */
export function OrgChartPage() {
  const { t } = useTranslation(REORG_NS);
  const [asOf, setAsOf] = useState(today);
  const [root, setRoot] = useState<UUID | undefined>();
  const [withPositions, setWithPositions] = useState(false);
  const [q, setQ] = useState('');
  const [collapsed, setCollapsed] = useState<Set<UUID>>(new Set());
  const chart = useOrgChart({ asOf, root, positions: withPositions });
  const forest = useMemo(
    () => buildChart(chart.data?.units ?? [], chart.data?.positions ?? []),
    [chart.data],
  );
  const search = q.trim().toLowerCase();

  const toggle = (id: UUID) =>
    setCollapsed((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });

  const render = (n: Node) => {
    if (!matches(n, search)) return null;
    const open = !collapsed.has(n.unit.id) || !!search;
    const u = n.unit;
    return (
      <li key={u.id} style={{ listStyle: 'none', margin: '8px 0 8px 0' }}>
        <div style={box} data-testid={`unit-${u.code}`}>
          <Space direction="vertical" size={2} style={{ width: '100%' }}>
            <Space wrap>
              {n.children.length > 0 ? (
                <Button
                  size="small"
                  type="text"
                  aria-expanded={open}
                  aria-label={`${u.code}`}
                  onClick={() => toggle(u.id)}
                >
                  {open ? '▾' : '▸'}
                </Button>
              ) : null}
              <Typography.Text strong>{u.name}</Typography.Text>
              <code>{u.code}</code>
              {u.typeName ? <Tag>{u.typeName}</Tag> : null}
            </Space>
            <Typography.Text type="secondary">
              {u.managerName || u.managerPositionHolders?.length
                ? t('chart.manager', { name: u.managerName ?? u.managerPositionHolders?.join(', ') })
                : t('chart.noManager')}
            </Typography.Text>
            <Typography.Text>
              {t('chart.stats', {
                positions: u.positionCount,
                filled: formatFte(u.filledFte),
                budget: formatFte(u.fteBudget),
                vacant: u.vacantPositions,
              })}
              {u.inRecruitment > 0 ? (
                <Tag color="blue" style={{ marginLeft: 8 }}>
                  {t('chart.recruiting', { count: u.inRecruitment })}
                </Tag>
              ) : null}
            </Typography.Text>
            {withPositions && n.positions.length > 0 ? (
              <ul style={{ paddingLeft: 16, margin: 0 }}>
                {n.positions.map((p) => (
                  <li key={p.id}>
                    <code>{p.code}</code> {p.title}{' '}
                    {p.holders.length > 0
                      ? p.holders.map((h) => h.displayName ?? h.employeeNo).join(', ')
                      : null}
                    {p.vacant ? (
                      <Tag color="orange" style={{ marginLeft: 4 }}>
                        {t('chart.vacant')}
                      </Tag>
                    ) : null}
                  </li>
                ))}
              </ul>
            ) : null}
          </Space>
        </div>
        {open && n.children.length > 0 ? (
          <ul style={{ paddingLeft: 32, borderLeft: '1px dashed #bfbfbf', marginLeft: 12 }}>
            {n.children.map(render)}
          </ul>
        ) : null}
      </li>
    );
  };

  return (
    <div>
      <PageHeader
        title={t('chart.title')}
        subTitle={t('chart.subtitle')}
        extra={
          <Button icon={<PrinterOutlined />} onClick={() => window.print()}>
            {t('chart.print')}
          </Button>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <AsOfPicker value={asOf} onChange={setAsOf} />
        <OrgUnitTreeSelect
          allowClear
          asOf={asOf}
          style={{ width: 280 }}
          placeholder={t('chart.root')}
          value={root}
          onChange={setRoot}
        />
        <Space>
          <Switch checked={withPositions} onChange={setWithPositions} aria-label={t('chart.showPositions')} />
          {t('chart.showPositions')}
        </Space>
        <Input.Search allowClear style={{ width: 240 }} placeholder={t('chart.search')} onChange={(e) => setQ(e.target.value)} />
        <Button onClick={() => setCollapsed(new Set())}>{t('chart.expandAll')}</Button>
        <Button
          onClick={() =>
            setCollapsed(new Set((chart.data?.units ?? []).filter((u) => u.parentId).map((u) => u.id)))
          }
        >
          {t('chart.collapseAll')}
        </Button>
      </Space>
      {chart.error ? <ProblemAlert error={chart.error} /> : null}
      <Card loading={chart.isLoading}>
        {forest.length === 0 ? <Empty description={t('chart.empty')} /> : <ul style={{ paddingLeft: 0 }}>{forest.map(render)}</ul>}
      </Card>
    </div>
  );
}
