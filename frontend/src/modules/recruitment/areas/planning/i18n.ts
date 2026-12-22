import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';
import navVi from './i18n/nav.vi.json';
import navEn from './i18n/nav.en.json';

/** Namespace `rec-planning`: staffing plans, requisitions, openings, postings, planning reports (Dev1 area). */
export const PLANNING_NS = 'rec-planning';
registerNamespace(PLANNING_NS, { vi, en });
/** Menu labels `common:nav.rec.*` of this area. */
extendCommon({ vi: navVi, en: navEn });

/** Messages for this area's problem codes (`common:error.<code>`). */
registerProblemMessages({
  vi: {
    'requisition-not-approved': 'Yêu cầu tuyển dụng chưa được duyệt',
    'opening-vacancies-exceed-requisition': 'Tổng số lượng các vị trí vượt số lượng của yêu cầu tuyển dụng',
    'opening-not-open': 'Vị trí chưa mở tuyển',
    'posting-exists': 'Kênh này đã có tin đăng đang hoạt động',
    'visibility-forbids-channel': 'Phạm vi của vị trí không cho phép đăng lên kênh này',
    'discriminatory-content': 'Nội dung có từ khóa có thể phân biệt đối xử; cần xác nhận trước khi đăng',
    'out-of-band-justification-required': 'Lương ngoài khung cần giải trình',
    'plan-lines-need-remap': 'Kế hoạch còn dòng cần chuyển đơn vị',
  },
  en: {
    'requisition-not-approved': 'The requisition is not approved',
    'opening-vacancies-exceed-requisition': 'The openings would have more vacancies than the requisition',
    'opening-not-open': 'The opening is not open',
    'posting-exists': 'This channel already has a live posting',
    'visibility-forbids-channel': 'The opening visibility does not allow this channel',
    'discriminatory-content': 'The text has possibly discriminatory terms; confirm before publishing',
    'out-of-band-justification-required': 'A salary out of the band needs a justification',
    'plan-lines-need-remap': 'The plan has lines to remap',
  },
});
