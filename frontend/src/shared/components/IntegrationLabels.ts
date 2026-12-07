import { useTranslation } from 'react-i18next';

/**
 * Labels for integration event types (`people.AssignmentChanged`) and inbox consumers (`hr.salary.due`,
 * `hr.inbox.<eventType>`), so operations pages show names instead of codes. The codes contain dots, so they are
 * looked up in the `common:integration.*` objects rather than as i18next key paths. An unknown code shows as is.
 */
export function useIntegrationLabels() {
  const { t } = useTranslation();
  const events = t('integration.event', { returnObjects: true }) as Record<string, string>;
  const consumers = t('integration.consumer', { returnObjects: true }) as Record<string, string>;
  const event = (code: string) => events[code] ?? code;
  const consumer = (code: string) => {
    if (consumers[code]) return consumers[code];
    if (code.startsWith('hr.inbox.')) return t('integration.receive', { event: event(code.slice('hr.inbox.'.length)) });
    return code;
  };
  /** Consumer filter options: the known consumers whose code starts with `prefix`, plus any seen in `rows`. */
  const consumerOptions = (prefix: string, rows: { consumer: string }[] | undefined) =>
    [...new Set([...Object.keys(consumers).filter((c) => c.startsWith(prefix)), ...(rows ?? []).map((r) => r.consumer)])]
      .map((c) => ({ value: c, label: consumer(c) }))
      .sort((a, b) => a.label.localeCompare(b.label));
  return { event, consumer, consumerOptions };
}
