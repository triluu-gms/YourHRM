import { Alert, type AlertProps } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem, problemMessageParams } from '@/shared/api';

/** A rule violation carried by a problem (`violations` extension), e.g. the dependant eligibility checks. */
interface Violation {
  code: string;
  message?: string;
  month?: string;
}

const monthLabel = (iso?: string) => (iso && /^\d{4}-\d{2}/.test(iso) ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : iso);

/**
 * Shows an API problem (RFC 9457) translated by its `code`, with field errors or rule violations when present.
 * The server's `detail` is English (FE-BUG-010): it is the message only when the code has no translation, and is
 * added under a translated title only when the UI is in English. Violations are translated by
 * `error.violation-<code>` (params: `month` as MM/YYYY), falling back to their server message. The message itself gets
 * `problemMessageParams` (e.g. `maxMb` for `upload-too-large`).
 */
export function ProblemAlert({ error, ...rest }: { error: unknown } & Omit<AlertProps, 'message' | 'type'>) {
  const { t, i18n } = useTranslation();
  if (!error) return null;
  if (error instanceof ApiProblem) {
    const { code, detail, errors } = error.problem;
    const translated = i18n.exists(`error.${code}`);
    const message = translated ? t(`error.${code}`, problemMessageParams(error.problem)) : (detail ?? t('error.generic'));
    const violations = Array.isArray(error.problem.violations)
      ? (error.problem.violations as Violation[]).filter((v) => v && typeof v.code === 'string')
      : [];
    const english = i18n.language?.startsWith('en');
    return (
      <Alert
        type={error.status >= 500 ? 'error' : 'warning'}
        showIcon
        message={message}
        description={
          errors && errors.length > 0 ? (
            <ul style={{ margin: 0, paddingLeft: 16 }}>
              {errors.map((e, i) => (
                <li key={i}>
                  <b>{e.field}</b>: {e.message}
                </li>
              ))}
            </ul>
          ) : violations.length > 0 ? (
            <ul style={{ margin: 0, paddingLeft: 16 }}>
              {violations.map((v, i) => (
                <li key={i}>
                  {t(`error.violation-${v.code}`, { month: monthLabel(v.month), defaultValue: v.message ?? v.code })}
                </li>
              ))}
            </ul>
          ) : english && translated && detail && message !== detail ? (
            detail
          ) : undefined
        }
        {...rest}
      />
    );
  }
  const message = error instanceof Error ? error.message : String(error);
  return <Alert type="error" showIcon message={message || t('error.generic')} {...rest} />;
}
