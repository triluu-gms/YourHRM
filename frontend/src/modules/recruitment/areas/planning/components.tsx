import { Button, Form, Input, Select, Space, Tag, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { StatusTag } from '@/shared/components';
import { HIRING_TEAM_ROLES, type Classification, type TeamMember } from './api';
import { useLegalEntities, useOrgUnits } from './queries';
import { PLANNING_NS } from './i18n';

/** Status tag with this area's labels (plans, requisitions, openings, postings). */
export function RecStatus({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(PLANNING_NS);
  return <StatusTag status={status} labels={status ? { [status]: t(`status.${status}`, { defaultValue: status }) } : undefined} />;
}

const CLASS_COLOURS: Record<Classification, string> = { WITHIN_PLAN: 'green', OVER_PLAN: 'orange', UNPLANNED: 'red' };

export function ClassificationTag({ value }: { value: Classification }) {
  const { t } = useTranslation(PLANNING_NS);
  return <Tag color={CLASS_COLOURS[value]}>{t(`classification.${value}`)}</Tag>;
}

export function LegalEntitySelect(props: SelectProps<UUID>) {
  const query = useLegalEntities();
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={query.isLoading}
      options={(query.data ?? []).map((le) => ({
        value: le.id,
        label: `${le.code} – ${le.current?.shortName ?? le.current?.legalNameVi ?? ''}`,
      }))}
      {...props}
    />
  );
}

export function OrgUnitSelect({ legalEntityId, ...props }: SelectProps<UUID> & { legalEntityId?: UUID }) {
  const query = useOrgUnits();
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={query.isLoading}
      options={(query.data ?? [])
        .filter((u) => !legalEntityId || !u.legalEntityId || u.legalEntityId === legalEntityId)
        .map((u) => ({ value: u.id, label: `${u.code} – ${u.nameVi ?? u.nameEn ?? ''}` }))}
      {...props}
    />
  );
}

/** Org unit label from the Core lookup (falls back to the id prefix). */
export function useOrgUnitName() {
  const query = useOrgUnits();
  return (id?: UUID | null, fallback?: string | null) => {
    if (!id) return '—';
    const u = query.data?.find((x) => x.id === id);
    return u ? `${u.code} – ${u.nameVi ?? u.nameEn ?? ''}` : (fallback ?? id.slice(0, 8));
  };
}

/** Only members whose role is in the catalogue (legacy free-text roles are left for the user to re-pick). */
export function catalogueTeam(team: TeamMember[] | null | undefined): TeamMember[] {
  return (team ?? []).filter((m) => (HIRING_TEAM_ROLES as readonly string[]).includes(m.role));
}

/** D-rec-int-07: hiring-team rows of a form (`hiringTeam`), the role picked from the fixed catalogue. */
export function HiringTeamFields() {
  const { t } = useTranslation(PLANNING_NS);
  return (
    <Form.Item label={t('team.title')}>
      <Form.List name="hiringTeam">
        {(fields, { add, remove }) => (
          <>
            {fields.map((f) => (
              <Space key={f.key} align="baseline" wrap>
                <Form.Item name={[f.name, 'userAccountId']} rules={[{ required: true, message: t('team.userRequired') }]}>
                  <Input aria-label={t('team.user')} placeholder={t('team.user')} style={{ width: 300 }} />
                </Form.Item>
                <Form.Item name={[f.name, 'role']} rules={[{ required: true, message: t('team.roleRequired') }]}>
                  <Select
                    aria-label={t('team.role')}
                    placeholder={t('team.role')}
                    style={{ width: 200 }}
                    options={HIRING_TEAM_ROLES.map((r) => ({ value: r, label: t(`teamRole.${r}`) }))}
                  />
                </Form.Item>
                <Button aria-label={t('team.remove')} onClick={() => remove(f.name)}>
                  −
                </Button>
              </Space>
            ))}
            <Button onClick={() => add({ role: 'RECRUITER' })}>{t('team.add')}</Button>
          </>
        )}
      </Form.List>
    </Form.Item>
  );
}

/** The hiring team as role tags. */
export function HiringTeamTags({ team }: { team: TeamMember[] | null | undefined }) {
  const { t } = useTranslation(PLANNING_NS);
  if (!team || team.length === 0) return null;
  return (
    <Space size={4} wrap>
      {team.map((m) => (
        <Tag key={`${m.userAccountId}-${m.role}`}>
          {t(`teamRole.${m.role}`, { defaultValue: m.role })} · {m.userAccountId.slice(0, 8)}
        </Tag>
      ))}
    </Space>
  );
}
