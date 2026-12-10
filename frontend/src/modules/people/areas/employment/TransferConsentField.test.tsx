import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { renderPage, screen, userEvent, waitFor } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import { TRANSFER_CONSENT_DOC, TransferConsentField } from './TransferConsentField';

const EMP = '018f0000-0000-7000-8000-0000000000e1';
const PERSON = '018f0000-0000-7000-8000-0000000000e2';

const doc = (id: string, title: string, documentTypeCode: string, status: string) => ({
  id,
  title,
  documentTypeCode,
  status,
  ownerEntityType: 'hr.employment',
  ownerEntityId: EMP,
});

function Harness() {
  const [value, setValue] = useState<string | null>(null);
  return (
    <>
      <TransferConsentField employmentId={EMP} personId={PERSON} value={value} onChange={setValue} />
      <output data-testid="value">{value ?? ''}</output>
    </>
  );
}

describe('TransferConsentField', () => {
  it('offers the usable consents of the employment and selects a fresh upload', async () => {
    let uploaded: FormData | undefined;
    let listOwner: string | null = null;
    server.use(
      http.get(`${API}/core/documents`, ({ request }) => {
        listOwner = new URL(request.url).searchParams.get('ownerEntityType');
        return HttpResponse.json([
          doc('c1', 'Consent March', TRANSFER_CONSENT_DOC, 'ACTIVE'),
          doc('c2', 'Infected scan', TRANSFER_CONSENT_DOC, 'QUARANTINED'),
          doc('x1', 'Other paper', 'HR_SEPARATION_EVIDENCE', 'ACTIVE'),
        ]);
      }),
      http.post(`${API}/core/documents`, async ({ request }) => {
        uploaded = await request.formData();
        return HttpResponse.json(doc('c3', 'consent.pdf', TRANSFER_CONSENT_DOC, 'PENDING_SCAN'), { status: 201 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<Harness />);
    await user.click(await screen.findByRole('combobox', { name: /Employee consent/ }));
    expect(await screen.findByTitle('Consent March')).toBeInTheDocument();
    expect(screen.queryByTitle('Infected scan')).not.toBeInTheDocument();
    expect(screen.queryByTitle('Other paper')).not.toBeInTheDocument();
    expect(listOwner).toBe('hr.employment');

    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await user.upload(input, new File(['%PDF'], 'consent.pdf', { type: 'application/pdf' }));
    await waitFor(() => expect(screen.getByTestId('value')).toHaveTextContent('c3'));
    expect(uploaded?.get('documentTypeCode')).toBe(TRANSFER_CONSENT_DOC);
    expect(uploaded?.get('ownerEntityId')).toBe(EMP);
    expect(uploaded?.get('subjectPersonId')).toBe(PERSON);
  });
});
