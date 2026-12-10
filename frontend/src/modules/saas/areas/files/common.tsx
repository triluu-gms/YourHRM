import { Select, Tooltip, type SelectProps } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { reauthenticate as reauthenticateWith } from '@/shared/auth';
import { MASKED_CELL } from './api';
import { FILES_NS } from './i18n';
import { useLegalEntities, type LegalEntityOption } from './queries';

/** Picks the Vietnamese or English text of a bilingual pair, falling back to the other one. */
export function useBilingual() {
  const { i18n } = useTranslation();
  const en = i18n.language?.startsWith('en');
  return (vi?: string | null, enText?: string | null, fallback = '') => (en ? enText || vi : vi || enText) || fallback;
}

const entityName = (le: LegalEntityOption, en: boolean) =>
  le.current?.shortName || (en ? le.current?.legalNameEn || le.current?.legalNameVi : le.current?.legalNameVi) || le.code;

export function LegalEntityPicker(props: Omit<SelectProps<UUID>, 'options'>) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  return (
    <Select<UUID>
      allowClear
      showSearch
      optionFilterProp="label"
      loading={q.isLoading}
      options={(q.data ?? []).map((le) => ({ value: le.id, label: entityName(le, i18n.language.startsWith('en')) }))}
      {...props}
    />
  );
}

export function LegalEntityLabel({ id }: { id?: UUID | null }) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  if (!id) return <>—</>;
  const le = q.data?.find((x) => x.id === id);
  return <span title={id}>{le ? entityName(le, i18n.language.startsWith('en')) : id.slice(0, 8)}</span>;
}

/** A module code (`hr`, `pay`, `core`, `att`, `saas`) as its translated name. */
export function useModuleName() {
  const { t } = useTranslation(FILES_NS);
  return (module: string) => t(`module.${module}`, { defaultValue: module });
}

/** A preview cell: the framework's masked marker is shown as a masked value with an explanation. */
export function PreviewCell({ value }: { value: string | null | undefined }) {
  const { t } = useTranslation();
  if (value === MASKED_CELL) {
    return (
      <Tooltip title={t('common.masked')}>
        <span aria-label={t('common.masked')} style={{ color: 'rgba(0,0,0,0.45)', letterSpacing: 2 }}>
          {MASKED_CELL}
        </span>
      </Tooltip>
    );
  }
  return <>{value ?? ''}</>;
}

/** Sends the user to authenticate again with step-up (ADR-0005; 403 `step-up-required`), back to `returnTo` after. */
export function reauthenticate(returnTo: string = window.location.pathname + window.location.search) {
  reauthenticateWith(returnTo, { acr: 'step-up' });
}
