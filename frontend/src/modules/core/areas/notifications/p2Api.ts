import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISOInstant, type UUID } from '@/shared/api';
import type { PlaceholderKind, TemplatePreview } from './api';

// Dev3 core-p2: tenant template overrides (BR-CORE-071) and the caller's preferences (BR-CORE-072/073).

// ------------------------------------------------------------------------------------------------ overrides

/** `NotificationTemplateOverrideService.Override`. */
export interface TemplateOverride {
  id: UUID;
  templateVersion: number;
  subject?: string | null;
  body: string;
  bodyFormat: string;
  updatedAt: ISOInstant;
  updatedBy?: UUID | null;
}

/** `NotificationTemplateOverrideService.Entry`: one event × channel × locale with the vendor text and the override. */
export interface OverrideEntry {
  eventCode: string;
  category: string;
  mandatory: boolean;
  channel: string;
  locale: string;
  placeholders: { name: string; kind: PlaceholderKind }[];
  vendorSubject?: string | null;
  vendorBody?: string | null;
  vendorBodyFormat?: string | null;
  override?: TemplateOverride | null;
}

export interface OverrideInput {
  subject?: string | null;
  body: string;
  bodyFormat?: string | null;
}

/** Placeholders `{{name}}` used in a text that the event does not declare (`deepLink` is always available). */
export function unknownPlaceholders(text: string, declared: { name: string }[]): string[] {
  const allowed = new Set(['deepLink', ...declared.map((p) => p.name)]);
  const used = [...text.matchAll(/\{\{\s*([A-Za-z0-9_.]+)\s*\}\}/g)].map((m) => m[1] as string);
  return [...new Set(used.filter((n) => !allowed.has(n)))];
}

const entryPath = (e: Pick<OverrideEntry, 'eventCode' | 'channel' | 'locale'>) =>
  `/core/notification-template-overrides/${encodeURIComponent(e.eventCode)}/${e.channel}/${e.locale}`;

export const overridesApi = {
  list: () => http.get<OverrideEntry[]>('/core/notification-template-overrides'),
  save: (e: OverrideEntry, body: OverrideInput) => http.put<OverrideEntry>(entryPath(e), body),
  revert: (e: OverrideEntry) => http.delete<OverrideEntry>(entryPath(e)),
  preview: (e: OverrideEntry, body: OverrideInput & { sample?: Record<string, unknown> }) =>
    http.post<TemplatePreview>(`${entryPath(e)}/preview`, body),
};

// ------------------------------------------------------------------------------------------------ preferences

/** `NotificationPreferenceService.CategoryPreference`. */
export interface CategoryPreference {
  category: string;
  mandatory: boolean;
  availableChannels: string[];
  channels: string[];
  digest: boolean;
  customised: boolean;
}

/** `NotificationPreferenceService.DeliverySettings` (times as HH:mm[:ss]). */
export interface DeliverySettings {
  quietFrom?: string | null;
  quietTo?: string | null;
  digestTime?: string | null;
  fallbackChannel?: string | null;
}

export interface Preferences {
  categories: CategoryPreference[];
  settings: DeliverySettings;
}

export interface PreferencesUpdate {
  categories?: { category: string; channels: string[]; digest?: boolean }[];
  settings?: DeliverySettings;
}

export const preferencesApi = {
  mine: () => http.get<Preferences>('/core/me/notification-preferences'),
  update: (body: PreferencesUpdate) => http.put<Preferences>('/core/me/notification-preferences', body),
};

// ------------------------------------------------------------------------------------------------ queries

export const notificationP2Keys = {
  overrides: ['core', 'notification-template-overrides'] as const,
  preferences: ['core', 'me', 'notification-preferences'] as const,
};

export function useOverrides() {
  return useQuery({ queryKey: notificationP2Keys.overrides, queryFn: overridesApi.list });
}

export function useSaveOverride() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ entry, body }: { entry: OverrideEntry; body: OverrideInput }) => overridesApi.save(entry, body),
    onSuccess: () => void qc.invalidateQueries({ queryKey: notificationP2Keys.overrides }),
  });
}

export function useRevertOverride() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (entry: OverrideEntry) => overridesApi.revert(entry),
    onSettled: () => void qc.invalidateQueries({ queryKey: notificationP2Keys.overrides }),
  });
}

export function useOverridePreview() {
  return useMutation({
    mutationFn: ({ entry, body }: { entry: OverrideEntry; body: OverrideInput & { sample?: Record<string, unknown> } }) =>
      overridesApi.preview(entry, body),
  });
}

export function useMyPreferences() {
  return useQuery({ queryKey: notificationP2Keys.preferences, queryFn: preferencesApi.mine });
}

export function useUpdatePreferences() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: PreferencesUpdate) => preferencesApi.update(body),
    onSuccess: (data) => qc.setQueryData(notificationP2Keys.preferences, data),
  });
}
