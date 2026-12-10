import type { TFunction } from 'i18next';
import type { AUDIT_NS } from './i18n';

type T = TFunction<typeof AUDIT_NS>;

/** A known action's label, else the code itself (modules add business verbs of their own). */
export function actionLabel(t: T, action: string): string {
  return t(`action.${action}`, { defaultValue: action });
}

/** Owner schema → module name. */
export function moduleLabel(t: T, module: string): string {
  return t(`module.${module}`, { defaultValue: module });
}

/** First block of a UUID, enough to tell rows apart; the full id is in the title / detail. */
export function shortId(id: string): string {
  return id.length > 8 ? `${id.slice(0, 8)}…` : id;
}
