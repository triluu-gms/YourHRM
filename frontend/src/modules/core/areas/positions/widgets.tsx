import { useMemo, type CSSProperties } from 'react';
import { Select, Tag, TreeSelect } from 'antd';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import type { OrgUnit } from '../employer/api';
import { buildOrgTree, orgUnitLabel, type OrgTreeNode } from '../employer/orgTree';
import { useOrgTree } from '../employer/queries';
import type { PositionStatus } from './api';
import { usePositions } from './queries';
import { POSITIONS_NS } from './i18n';

const STATUS_COLOURS: Record<string, string> = {
  PROPOSED: 'blue',
  ACTIVE: 'green',
  FROZEN: 'orange',
  CLOSED: 'default',
};

export function PositionStatusTag({ status }: { status: PositionStatus | string }) {
  const { t } = useTranslation(POSITIONS_NS);
  return <Tag color={STATUS_COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

interface TreeOption {
  value: UUID;
  title: string;
  children: TreeOption[];
}

/** Active org units as of a date as a tree picker; `filter` limits the units offered (e.g. one legal entity). */
export function OrgUnitTreeSelect({
  value,
  onChange,
  asOf,
  filter,
  id,
  allowClear,
  placeholder,
  style,
  disabled,
}: {
  value?: UUID | null;
  onChange?: (id: UUID | undefined) => void;
  asOf?: ISODate;
  filter?: (u: OrgUnit) => boolean;
  id?: string;
  allowClear?: boolean;
  placeholder?: string;
  style?: CSSProperties;
  disabled?: boolean;
}) {
  const { i18n } = useTranslation();
  const tree = useOrgTree({ asOf });
  const data = useMemo(() => {
    const units = (tree.data ?? []).filter((u) => u.status === 'ACTIVE' && (!filter || filter(u)));
    const toNode = (n: OrgTreeNode): TreeOption => ({
      value: n.unit.id,
      title: orgUnitLabel(n.unit, i18n.language),
      children: n.children.map(toNode),
    });
    return buildOrgTree(units).map(toNode);
  }, [tree.data, filter, i18n.language]);
  return (
    <TreeSelect
      id={id}
      value={value ?? undefined}
      onChange={(v) => onChange?.((v as UUID | undefined) ?? undefined)}
      allowClear={allowClear}
      showSearch
      treeNodeFilterProp="title"
      treeDefaultExpandAll
      loading={tree.isLoading}
      treeData={data}
      placeholder={placeholder}
      style={style}
      disabled={disabled}
    />
  );
}

/** Positions open on a date (optionally of one legal entity), excluding `exclude`. */
export function PositionSelect({
  value,
  onChange,
  asOf,
  legalEntityId,
  exclude,
  id,
  allowClear,
  placeholder,
  style,
}: {
  value?: UUID | null;
  onChange?: (id: UUID | undefined) => void;
  asOf?: ISODate;
  legalEntityId?: UUID;
  exclude?: UUID;
  id?: string;
  allowClear?: boolean;
  placeholder?: string;
  style?: CSSProperties;
}) {
  const query = usePositions({ asOf, legalEntityId });
  const options = (query.data ?? [])
    .filter((p) => p.id !== exclude && p.status !== 'CLOSED')
    .map((p) => ({ value: p.id, label: `${p.code} – ${p.title}` }));
  return (
    <Select
      id={id}
      value={value ?? undefined}
      onChange={(v) => onChange?.(v ?? undefined)}
      allowClear={allowClear}
      showSearch
      optionFilterProp="label"
      loading={query.isLoading}
      options={options}
      placeholder={placeholder}
      style={style}
    />
  );
}

/** FTE with two decimals at most, without trailing zeros. */
export const formatFte = (v: number | null | undefined) =>
  v == null ? '—' : Number(v).toLocaleString('vi-VN', { maximumFractionDigits: 2 });
