import type { FormDefinition } from '@/shared/components';
import { FAMILY_NS } from './i18n';

/**
 * The family member form as a customisable form (BR-SAAS-028): the tenant admin may reorder, relabel or hide the
 * optional fields. Relationship and full name are required by `FamilyMemberService` and stay visible.
 */
export const familyMemberForm: FormDefinition = {
  key: 'people.family_member',
  ns: FAMILY_NS,
  titleKey: 'members.formName',
  fields: [
    { key: 'relationshipCode', labelKey: 'members.relationship', locked: true },
    { key: 'fullName', labelKey: 'members.fullName', locked: true },
    { key: 'birthDate', labelKey: 'members.birthDate' },
    { key: 'nationalId', labelKey: 'members.nationalId' },
    { key: 'taxCode', labelKey: 'members.taxCode' },
    { key: 'hasIncomeAboveThreshold', labelKey: 'members.income' },
    { key: 'averageMonthlyIncome', labelKey: 'members.averageIncome' },
    { key: 'disabled', labelKey: 'members.disabled' },
    { key: 'deceased', labelKey: 'members.deceased' },
  ],
};
