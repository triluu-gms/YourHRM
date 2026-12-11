import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { AppendixView, ContractView, ExpiringContract } from './api';
import { AppendixSelect, ExpiringContractSelect } from './pickers';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const C1 = '018f0000-0000-7000-8000-0000000000c1';
const C2 = '018f0000-0000-7000-8000-0000000000c2';

const contract = (id: string, contractNo: string, status: ContractView['status']): ContractView => ({
  id,
  employmentId: EMP,
  contractNo,
  contractTypeCode: 'DEFINITE',
  startDate: '2025-03-01',
  status,
  version: 1,
});

const appendix = (id: string, appendixNo: string, status: AppendixView['status']): AppendixView => ({
  id,
  contractId: C1,
  employmentId: EMP,
  contractNo: 'HD-001',
  appendixNo,
  effectiveDate: '2026-06-01',
  changes: {},
  payTermsMasked: false,
  status,
  version: 1,
});

const expiring = (contractId: string, employeeNo: string, followingContractId: string | null): ExpiringContract => ({
  contractId,
  employmentId: EMP,
  employeeNo,
  contractNo: `HD-${employeeNo}`,
  contractTypeCode: 'DEFINITE',
  endDate: '2026-12-31',
  status: 'ACTIVE',
  daysLeft: 21,
  followingContractId,
});

describe('AppendixSelect', () => {
  it('offers the non-cancelled appendices of the employment by number, never a raw id', async () => {
    server.use(
      http.get(`${API}/people/employments/${EMP}/contracts`, () =>
        HttpResponse.json([contract(C1, 'HD-001', 'ACTIVE'), contract(C2, 'HD-000', 'CANCELLED')]),
      ),
      http.get(`${API}/people/contracts/${C1}/appendices`, () =>
        HttpResponse.json([appendix('a1', 'PL-01', 'SIGNED'), appendix('a2', 'PL-02', 'CANCELLED')]),
      ),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<AppendixSelect employmentId={EMP} aria-label="appendix" />);
    await user.click(await screen.findByRole('combobox', { name: 'appendix' }));
    expect(await screen.findByTitle(/^PL-01 · HD-001 · .* · Signed$/)).toBeInTheDocument();
    expect(screen.queryByTitle(/PL-02/)).not.toBeInTheDocument();
  });
});

describe('ExpiringContractSelect', () => {
  it('offers expiring contracts that were not renewed, labelled by employee and contract number', async () => {
    let withinDays: string | null = null;
    server.use(
      http.get(`${API}/people/contracts/expiring`, ({ request }) => {
        withinDays = new URL(request.url).searchParams.get('withinDays');
        return HttpResponse.json([expiring(C1, 'NV0001', null), expiring(C2, 'NV0002', 'renewed')]);
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<ExpiringContractSelect aria-label="contract" />);
    await user.click(await screen.findByRole('combobox', { name: 'contract' }));
    expect(await screen.findByTitle(/^NV0001 · HD-NV0001 · ends .* · 21 days left$/)).toBeInTheDocument();
    expect(screen.queryByTitle(/NV0002/)).not.toBeInTheDocument();
    expect(withinDays).toBe('366');
  });
});
