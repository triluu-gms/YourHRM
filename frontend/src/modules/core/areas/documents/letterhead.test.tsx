import { describe, expect, it } from 'vitest';
import { API, HttpResponse, mswHttp as http, server } from '@/test/server';
import { meWith } from '@/test/fixtures';
import { renderPage, screen, userEvent, waitFor, within } from '@/test/render';
import { changeLanguage } from '@/shared/i18n';
import type { DocumentView } from './api';
import { LegalEntityLetterheadCard } from './LegalEntityLetterheadCard';

const LE = '018f0000-0000-7000-8000-0000000006a1';
const SEAL = '018f0000-0000-7000-8000-0000000006b1';
const LETTERHEAD = '018f0000-0000-7000-8000-0000000006b2';

const doc = (id: string, type: string, status: DocumentView['status'], fileName: string): DocumentView => ({
  id,
  documentTypeCode: type,
  ownerModule: 'core',
  ownerEntityType: 'core.legal_entity',
  ownerEntityId: LE,
  legalEntityId: LE,
  title: fileName,
  confidentiality: type === 'LE_SEAL' ? 'RESTRICTED' : 'INTERNAL',
  retentionClass: 'COMPANY_RECORDS',
  status,
  currentVersionNo: status === 'ACTIVE' ? 1 : 0,
  versions: [
    {
      versionNo: 1,
      fileName,
      mediaType: 'image/png',
      sizeBytes: 1200,
      sha256: 'x',
      source: 'UPLOAD',
      scanStatus: status === 'ACTIVE' ? 'CLEAN' : 'PENDING',
      createdAt: '2026-12-01T00:00:00Z',
    },
  ],
});

describe('LegalEntityLetterheadCard (BR-CORE-002/102)', () => {
  it('uploads a letterhead and assigns it once its scan is clean, keeping the seal', async () => {
    let assigned: unknown;
    let uploadedType: FormDataEntryValue | null = null;
    server.use(
      http.get(`${API}/core/legal-entities/${LE}/letterhead`, () =>
        HttpResponse.json({ legalEntityId: LE, letterheadDocumentId: null, sealDocumentId: SEAL }),
      ),
      http.get(`${API}/core/documents/${SEAL}`, () => HttpResponse.json(doc(SEAL, 'LE_SEAL', 'ACTIVE', 'dau.png'))),
      http.post(`${API}/core/documents`, async ({ request }) => {
        uploadedType = (await request.formData()).get('documentTypeCode');
        return HttpResponse.json(doc(LETTERHEAD, 'LE_LETTERHEAD', 'PENDING_SCAN', 'tieu-de.png'), { status: 201 });
      }),
      // the scan has come back clean by the time the card asks again
      http.get(`${API}/core/documents/${LETTERHEAD}`, () =>
        HttpResponse.json(doc(LETTERHEAD, 'LE_LETTERHEAD', 'ACTIVE', 'tieu-de.png')),
      ),
      http.post(`${API}/core/documents/${LETTERHEAD}/download-link`, () =>
        HttpResponse.json({ url: 'http://localhost/x.png', expiresAt: '2026-12-01T00:15:00Z' }),
      ),
      http.put(`${API}/core/legal-entities/${LE}/letterhead`, async ({ request }) => {
        assigned = await request.json();
        return new HttpResponse(null, { status: 204 });
      }),
    );
    await changeLanguage('en');
    const user = userEvent.setup();
    renderPage(<LegalEntityLetterheadCard legalEntityId={LE} />);

    const seal = await screen.findByTestId('letterhead-seal');
    expect(await within(seal).findByText('dau.png')).toBeInTheDocument();
    expect(within(seal).getByText('The seal image is restricted data: every view is audited.')).toBeInTheDocument();
    const letterhead = screen.getByTestId('letterhead-letterhead');
    expect(within(letterhead).getByText('Not assigned')).toBeInTheDocument();

    const file = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'tieu-de.png', { type: 'image/png' });
    await user.upload(letterhead.querySelector('input[type="file"]') as HTMLInputElement, file);

    await waitFor(() => expect(assigned).toEqual({ letterheadDocumentId: LETTERHEAD, sealDocumentId: SEAL }));
    expect(uploadedType).toBe('LE_LETTERHEAD');
    expect(await screen.findByText('Letterhead / seal updated.')).toBeInTheDocument();
  }, 20_000);

  it('only shows the images to a user who may not update the legal entity', async () => {
    server.use(
      http.get(`${API}/core/me`, () => HttpResponse.json(meWith('core.legal_entity.view'))),
      http.get(`${API}/core/legal-entities/${LE}/letterhead`, () =>
        HttpResponse.json({ legalEntityId: LE, letterheadDocumentId: null, sealDocumentId: null }),
      ),
    );
    await changeLanguage('en');
    renderPage(<LegalEntityLetterheadCard legalEntityId={LE} />);

    expect(await screen.findByText('Letterhead and seal')).toBeInTheDocument();
    await waitFor(() => expect(screen.getAllByText('Not assigned')).toHaveLength(2));
    expect(screen.queryByRole('button', { name: /Upload image/ })).not.toBeInTheDocument();
  }, 20_000);
});
