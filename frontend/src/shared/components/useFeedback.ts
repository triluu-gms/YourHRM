import { App } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiProblem, checkUploadSize, MAX_UPLOAD_BYTES, problemMessageParams } from '@/shared/api';

/**
 * Toasts for mutation outcomes, translating problem codes (`error.<code>`, with `problemMessageParams`).
 * `uploadAllowed(file)` is the client-side size check for upload inputs (D-rec-r3-dev4-03): false + the
 * `upload-too-large` toast when the file is over the limit (default: the global per-file limit `MAX_UPLOAD_BYTES`).
 */
export function useFeedback() {
  const { message } = App.useApp();
  const { t } = useTranslation();
  return {
    saved: (text?: string) => message.success(text ?? t('common.saved')),
    created: () => message.success(t('common.created')),
    deleted: () => message.success(t('common.deleted')),
    done: (text?: string) => message.success(text ?? t('common.done')),
    failed: (error: unknown) => {
      if (error instanceof ApiProblem) {
        message.error(
          t(`error.${error.code}`, {
            ...problemMessageParams(error.problem),
            defaultValue: error.problem.detail ?? t('error.generic'),
          }),
        );
      } else {
        message.error(error instanceof Error && error.message ? error.message : t('error.generic'));
      }
    },
    uploadAllowed: (file: Pick<Blob, 'size'>, maxBytes: number = MAX_UPLOAD_BYTES): boolean => {
      const problem = checkUploadSize(file, maxBytes);
      if (!problem) return true;
      message.error(t(`error.${problem.code}`, problemMessageParams(problem.problem)));
      return false;
    },
  };
}
