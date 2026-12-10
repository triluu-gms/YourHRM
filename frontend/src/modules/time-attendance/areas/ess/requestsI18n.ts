import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/requests.vi.json';
import en from './i18n/requests.en.json';

/** Namespace `att-ess-requests`: my correction requests and my overtime (register, consent, decline). */
export const ESS_REQUESTS_NS = 'att-ess-requests';
registerNamespace(ESS_REQUESTS_NS, { vi, en });

/** Problem codes of the ESS overtime actions (`OvertimeService.decline`). */
registerProblemMessages({
  vi: {
    'decline-not-allowed': 'Chỉ nhân viên mới có thể từ chối làm thêm giờ được lên kế hoạch cho mình.',
    'overtime-request-not-awaiting-consent': 'Chỉ có thể từ chối đề nghị làm thêm đang chờ bạn đồng ý.',
  },
  en: {
    'decline-not-allowed': 'Only the employee can decline overtime planned for them.',
    'overtime-request-not-awaiting-consent': 'Only overtime still waiting for your consent can be declined.',
  },
});
