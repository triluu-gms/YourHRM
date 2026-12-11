import { useState } from 'react';
import { Select, Space } from 'antd';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { useFeedback } from '@/shared/components';
import { DocumentLink, FilePickButton, uploadDocument, type UploadedDocument } from '../compliance/evidence';
import { employmentKeys } from './queries';
import './i18n';

const NS = 'people-employment';

/** `TemporaryTransferDocuments`: the consent scan belongs to the employment being transferred. */
export const TRANSFER_CONSENT_DOC = 'HR_TEMP_TRANSFER_CONSENT';
const OWNER = 'hr.employment';
/** What the backend accepts as a consent (a fresh upload is still being scanned). */
const USABLE = ['ACTIVE', 'PENDING_SCAN'];

interface ConsentDocument extends UploadedDocument {
  title: string;
  ownerEntityType: string;
  ownerEntityId: UUID;
}

const consentKey = (employmentId: UUID) => [...employmentKeys.employment(employmentId), 'transfer-consents'] as const;

/**
 * The employee's written consent to a temporary transfer over the yearly limit (Labour Code art. 29, BR-PPL-035):
 * pick a consent already uploaded for this employment or upload the scan here (Core document service); the form
 * value is the document id. Usable as a `Form.Item` child.
 */
export function TransferConsentField({
  employmentId,
  personId,
  value,
  onChange,
}: {
  employmentId: UUID;
  personId?: UUID;
  value?: UUID | null;
  onChange?: (id: UUID | null) => void;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const qc = useQueryClient();
  const [uploading, setUploading] = useState(false);
  const docs = useQuery({
    queryKey: consentKey(employmentId),
    queryFn: () =>
      http.get<ConsentDocument[]>('/core/documents', { params: { ownerEntityType: OWNER, ownerEntityId: employmentId } }),
  });
  const usable = (docs.data ?? []).filter((d) => d.documentTypeCode === TRANSFER_CONSENT_DOC && USABLE.includes(d.status));
  const selected = usable.find((d) => d.id === value);

  const upload = async (file: File) => {
    setUploading(true);
    try {
      const doc = await uploadDocument({ file, documentTypeCode: TRANSFER_CONSENT_DOC, ownerEntityId: employmentId, subjectPersonId: personId });
      await qc.invalidateQueries({ queryKey: consentKey(employmentId) });
      onChange?.(doc.id);
    } catch (e) {
      fb.failed(e);
    } finally {
      setUploading(false);
    }
  };

  return (
    <Space wrap>
      <Select<UUID>
        allowClear
        showSearch
        optionFilterProp="label"
        style={{ minWidth: 320 }}
        aria-label={t('assignments.consentDocumentId')}
        placeholder={t('assignments.consentPick')}
        notFoundContent={t('assignments.consentNone')}
        loading={docs.isLoading}
        value={value ?? undefined}
        onChange={(v) => onChange?.(v ?? null)}
        options={usable.map((d) => ({
          value: d.id,
          label: d.status === 'PENDING_SCAN' ? `${d.title} (${t('assignments.consentScanning')})` : d.title,
        }))}
      />
      <FilePickButton onFile={(f) => void upload(f)} loading={uploading}>
        {t('assignments.consentUpload')}
      </FilePickButton>
      {selected?.status === 'ACTIVE' ? <DocumentLink documentId={selected.id} /> : null}
    </Space>
  );
}
