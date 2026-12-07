import { useState } from 'react';
import { Alert, Button, Card, Checkbox, Col, Form, Input, Row, Select, Tag } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, StatusTag, useFeedback } from '@/shared/components';
import { CorePermissions as P } from '../../permissions';
import { useBankBranches, useBanks } from '../masterData/queries';
import {
  BANK_ACCOUNT_PURPOSES,
  type BankAccountPurpose,
  type BankAccountStatus,
  type LegalEntityBankAccount,
  type LegalEntityBankAccountRequest,
} from './api';
import { useLegalEntityBankAccounts, useSaveLegalEntityBankAccount } from './queries';
import { applyFieldErrors } from './formErrors';
import { EMPLOYER_NS } from './i18n';

/**
 * Payer bank accounts of a legal entity (BR-CORE-002, US-CORE-005): the payer side of bank payment files and pay
 * groups. The number is write-only; the list shows its last four digits.
 */
export function LegalEntityBankAccounts({ legalEntityId, readOnly }: { legalEntityId: UUID; readOnly?: boolean }) {
  const { t } = useTranslation();
  const { t: te } = useTranslation(EMPLOYER_NS);
  const query = useLegalEntityBankAccounts(legalEntityId);
  const canEdit = usePermission(P.LEGAL_ENTITY_UPDATE) && !readOnly;
  const [editing, setEditing] = useState<LegalEntityBankAccount | 'new' | null>(null);
  const statusLabels = { ACTIVE: te('bankAccount.status.ACTIVE'), INACTIVE: te('bankAccount.status.INACTIVE') };

  return (
    <Card
      title={te('bankAccount.title')}
      style={{ marginBottom: 16 }}
      extra={
        !readOnly ? (
          <PermissionGate anyOf={P.LEGAL_ENTITY_UPDATE}>
            <Button icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {te('bankAccount.add')}
            </Button>
          </PermissionGate>
        ) : null
      }
    >
      {query.data && query.data.length === 0 ? (
        <Alert type="info" showIcon message={te('bankAccount.empty')} style={{ marginBottom: 12 }} />
      ) : null}
      <DataTable<LegalEntityBankAccount>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        columns={[
          { title: te('bankAccount.field.bank'), key: 'bank', render: (_, a) => a.bankShortName ?? a.bankCode },
          { title: te('bankAccount.field.branch'), dataIndex: 'branchCode', render: (v?: string | null) => v ?? '—' },
          { title: te('bankAccount.field.accountNo'), dataIndex: 'accountNoLast4', render: (v: string) => <code>••••{v}</code> },
          { title: te('bankAccount.field.accountName'), dataIndex: 'accountName' },
          { title: te('bankAccount.field.currency'), dataIndex: 'currencyCode' },
          {
            title: te('bankAccount.field.purpose'),
            key: 'purpose',
            render: (_, a) => (
              <>
                {te(`bankAccount.purpose.${a.purpose}`)}
                {a.isDefault ? (
                  <Tag color="blue" style={{ marginLeft: 8 }}>
                    {te('bankAccount.default')}
                  </Tag>
                ) : null}
              </>
            ),
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={statusLabels} /> },
          ...(canEdit
            ? [
                {
                  title: '',
                  key: 'actions',
                  width: 60,
                  render: (_: unknown, a: LegalEntityBankAccount) => (
                    <Button
                      type="text"
                      icon={<EditOutlined />}
                      aria-label={te('bankAccount.edit')}
                      title={te('bankAccount.edit')}
                      onClick={() => setEditing(a)}
                    />
                  ),
                },
              ]
            : []),
        ]}
      />
      {editing ? (
        <BankAccountForm
          legalEntityId={legalEntityId}
          account={editing === 'new' ? null : editing}
          onClose={() => setEditing(null)}
        />
      ) : null}
    </Card>
  );
}

interface FormValues {
  bankCode?: string;
  branchCode?: string | null;
  accountNo?: string;
  accountName?: string;
  currencyCode?: string;
  purpose?: BankAccountPurpose;
  isDefault?: boolean;
  status?: BankAccountStatus;
}

function BankAccountForm({
  legalEntityId,
  account,
  onClose,
}: {
  legalEntityId: UUID;
  account: LegalEntityBankAccount | null;
  onClose: () => void;
}) {
  const { t: te } = useTranslation(EMPLOYER_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<FormValues>();
  const save = useSaveLegalEntityBankAccount(legalEntityId);
  const banks = useBanks('', false);
  const bankCode = Form.useWatch('bankCode', form);
  const branches = useBankBranches(bankCode, '');
  const creating = account === null;

  const initialValues: FormValues = account
    ? {
        bankCode: account.bankCode,
        branchCode: account.branchCode ?? null,
        accountName: account.accountName,
        currencyCode: account.currencyCode,
        purpose: account.purpose,
        isDefault: account.isDefault,
        status: account.status,
      }
    : { currencyCode: 'VND', purpose: 'SALARY', isDefault: false, status: 'ACTIVE' };

  const submit = async () => {
    let v: FormValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const accountNo = v.accountNo?.trim() ? v.accountNo.trim() : null;
    const body: LegalEntityBankAccountRequest = {
      bankCode: v.bankCode as string,
      branchCode: v.branchCode || null,
      accountNo,
      accountName: (v.accountName ?? '').trim(),
      currencyCode: (v.currencyCode ?? '').trim().toUpperCase() || 'VND',
      purpose: v.purpose as BankAccountPurpose,
      isDefault: !!v.isDefault,
      status: v.status ?? 'ACTIVE',
      ...(account ? { version: account.version } : {}),
    };
    try {
      await save.mutateAsync({ id: account?.id, body });
      if (creating) fb.created();
      else fb.saved();
      onClose();
    } catch (error) {
      applyFieldErrors(form, error);
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={creating ? te('bankAccount.add') : te('bankAccount.editTitle', { last4: account.accountNoLast4 })}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={640}
    >
      <Form<FormValues> form={form} layout="vertical" initialValues={initialValues}>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="bankCode" label={te('bankAccount.field.bank')} rules={[{ required: true, message: te('bankAccount.bankRequired') }]}>
              <Select
                showSearch
                optionFilterProp="label"
                loading={banks.isLoading}
                onChange={() => form.setFieldValue('branchCode', null)}
                options={(banks.data ?? []).map((b) => ({
                  value: b.bankCode,
                  label: `${b.shortName ?? b.bankCode} – ${b.nameVi}`,
                }))}
              />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="branchCode" label={te('bankAccount.field.branch')}>
              <Select
                allowClear
                showSearch
                optionFilterProp="label"
                disabled={!bankCode}
                loading={branches.isLoading}
                options={(branches.data ?? [])
                  .filter((b) => b.active || b.branchCode === account?.branchCode)
                  .map((b) => ({ value: b.branchCode, label: `${b.branchCode} – ${b.nameVi}` }))}
              />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item
              name="accountNo"
              label={te('bankAccount.field.accountNo')}
              extra={creating ? undefined : te('bankAccount.accountNoKeep', { last4: account.accountNoLast4 })}
              rules={[
                { required: creating, whitespace: true, message: te('bankAccount.accountNoRequired') },
                { pattern: /^[A-Za-z0-9\s.-]{4,40}$/, message: te('bankAccount.accountNoInvalid') },
              ]}
            >
              <Input autoComplete="off" placeholder={creating ? undefined : `••••${account.accountNoLast4}`} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item
              name="accountName"
              label={te('bankAccount.field.accountName')}
              rules={[{ required: true, whitespace: true, max: 200, message: te('bankAccount.accountNameRequired') }]}
            >
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="purpose" label={te('bankAccount.field.purpose')} rules={[{ required: true }]}>
              <Select options={BANK_ACCOUNT_PURPOSES.map((p) => ({ value: p, label: te(`bankAccount.purpose.${p}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item
              name="currencyCode"
              label={te('bankAccount.field.currency')}
              rules={[{ pattern: /^[A-Za-z]{3}$/, message: te('bankAccount.currencyInvalid') }]}
            >
              <Input maxLength={3} style={{ textTransform: 'uppercase' }} />
            </Form.Item>
          </Col>
          {!creating ? (
            <Col xs={24} md={8}>
              <Form.Item name="status" label={te('bankAccount.field.status')}>
                <Select
                  options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: te(`bankAccount.status.${s}`) }))}
                />
              </Form.Item>
            </Col>
          ) : null}
          <Col xs={24}>
            <Form.Item name="isDefault" valuePropName="checked" extra={te('bankAccount.defaultHint')}>
              <Checkbox>{te('bankAccount.isDefault')}</Checkbox>
            </Form.Item>
          </Col>
        </Row>
      </Form>
    </FormDrawer>
  );
}
