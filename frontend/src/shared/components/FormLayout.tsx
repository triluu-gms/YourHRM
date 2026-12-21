import { createContext, useContext, useMemo, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http } from '@/shared/api';

/*
 * No-code form customisation (BR-SAAS-028). A module declares a form (its fields and sections, which ones are locked)
 * and registers it in the shell registry (`customizableForms`); the tenant admin orders, hides and relabels them in
 * the SaaS editor; the form applies the published layout through <LayoutFields> / <LayoutField>. Presentation only:
 * the module's API keeps validating every request.
 */

export interface FormFieldDefinition {
  key: string;
  /** i18n key of the default label in the form's namespace. */
  labelKey: string;
  /** Cannot be hidden (required by the module or needed to make sense of the record). */
  locked?: boolean;
  section?: string;
}

export interface FormSectionDefinition {
  key: string;
  labelKey: string;
}

export interface FormDefinition {
  /** `<module>.<form>`, e.g. `people.family_member`. */
  key: string;
  /** i18n namespace of the labels. */
  ns: string;
  /** i18n key of the form's name (in `ns`). */
  titleKey: string;
  sections?: FormSectionDefinition[];
  fields: FormFieldDefinition[];
}

export interface LayoutItem {
  key: string;
  section?: string | null;
  labelVi?: string | null;
  labelEn?: string | null;
  hidden?: boolean;
}

export interface FormLayout {
  sections?: LayoutItem[];
  fields?: LayoutItem[];
}

export interface EffectiveLayout {
  formKey: string;
  version?: number | null;
  layout: FormLayout;
}

export const formLayoutKey = (formKey: string) => ['saas', 'form-layouts', formKey, 'effective'] as const;

/** The published layout of a form ({} = the module's default); errors fall back to the default. */
export function useFormLayout(formKey: string) {
  return useQuery({
    queryKey: formLayoutKey(formKey),
    queryFn: () => http.get<EffectiveLayout>(`/saas/form-layouts/${formKey}/effective`),
    staleTime: 5 * 60_000,
    retry: false,
  });
}

/** One field as the form shows it: position, label override for the UI language, hidden. */
export interface ResolvedItem {
  key: string;
  order: number;
  hidden: boolean;
  label?: string;
}

/** Merges a layout into a definition's list: listed items first in the layout's order, the others after them. */
export function resolveItems(
  defaults: { key: string; locked?: boolean }[],
  items: LayoutItem[] | undefined,
  lang: string,
): Map<string, ResolvedItem> {
  const byKey = new Map((items ?? []).map((it, i) => [it.key, { it, i }]));
  const out = new Map<string, ResolvedItem>();
  defaults.forEach((d, i) => {
    const found = byKey.get(d.key);
    const label = found ? (lang === 'en' ? found.it.labelEn : found.it.labelVi) : undefined;
    out.set(d.key, {
      key: d.key,
      order: found ? found.i : 1000 + i,
      hidden: !d.locked && !!found?.it.hidden,
      label: label || undefined,
    });
  });
  return out;
}

interface LayoutContextValue {
  fields: Map<string, ResolvedItem>;
  sections: Map<string, ResolvedItem>;
}

const LayoutContext = createContext<LayoutContextValue | null>(null);

/**
 * The fields of a customisable form, in the tenant's order (a flex column: each <LayoutField> takes its `order`). While
 * the layout loads, or without one, the module's default form is shown.
 */
export function LayoutFields({ form, children }: { form: FormDefinition; children: ReactNode }) {
  const { i18n } = useTranslation();
  const { data } = useFormLayout(form.key);
  const lang = i18n.language?.startsWith('en') ? 'en' : 'vi';
  const value = useMemo(
    () => ({
      fields: resolveItems(form.fields, data?.layout?.fields, lang),
      sections: resolveItems(form.sections ?? [], data?.layout?.sections, lang),
    }),
    [form.fields, form.sections, data, lang],
  );
  return (
    <LayoutContext.Provider value={value}>
      <div style={{ display: 'flex', flexDirection: 'column' }} data-form-layout={form.key}>
        {children}
      </div>
    </LayoutContext.Provider>
  );
}

/**
 * One field of a customisable form: hidden when the tenant hid it, placed in the tenant's order, rendered with the
 * tenant's label (or `label`, the module's default). Outside <LayoutFields> it renders as is.
 */
export function LayoutField({
  name,
  label,
  children,
}: {
  name: string;
  label: string;
  children: (label: string) => ReactNode;
}) {
  const ctx = useContext(LayoutContext);
  const item = ctx?.fields.get(name);
  if (item?.hidden) return null;
  return <div style={{ order: item?.order }}>{children(item?.label ?? label)}</div>;
}

/** A section of a customisable form (its fields inside it): hidden, ordered and titled like a field. */
export function LayoutSection({
  name,
  title,
  children,
}: {
  name: string;
  title: string;
  children: (title: string) => ReactNode;
}) {
  const ctx = useContext(LayoutContext);
  const item = ctx?.sections.get(name);
  if (item?.hidden) return null;
  return <div style={{ order: item?.order, display: 'flex', flexDirection: 'column' }}>{children(item?.label ?? title)}</div>;
}
