import { useState } from 'react';
import { Alert, Button, Space, Upload } from 'antd';
import { DeleteOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { useFeedback } from '@/shared/components';
import { documentsApi } from '../documents/api';
import { DocumentRef } from '../documents/DocumentRef';
import { EMPLOYER_NS } from './i18n';

/** `CoreDocumentTypes` of the legal representative's files (BR-CORE-002), both RESTRICTED. */
export type RepresentativeDocumentType = 'LE_REP_SIGNATURE' | 'LE_REP_ID_DOCUMENT';

const ACCEPT: Record<RepresentativeDocumentType, string> = {
  LE_REP_SIGNATURE: '.png,.jpg,.jpeg',
  LE_REP_ID_DOCUMENT: '.png,.jpg,.jpeg,.pdf',
};
const SCAN_POLLS = 30;
const SCAN_POLL_MS = 2_000;

/**
 * Form control (Ant `Form.Item` value / onChange) for a document of the legal representative on a legal entity
 * version (BR-CORE-002): the signature image or the identity document. The file is uploaded as a document of the
 * legal entity and becomes the value once its antivirus scan is clean - the server accepts only an ACTIVE document of
 * that type owned by the same legal entity (422 `invalid-representative-document`). The value is the document id; the
 * file itself is shown by title only and opened through an audited short-lived link.
 */
export function RepresentativeDocumentInput({
  legalEntityId,
  documentTypeCode,
  value,
  onChange,
  disabled = false,
}: {
  legalEntityId: UUID;
  documentTypeCode: RepresentativeDocumentType;
  value?: UUID | null;
  onChange?: (value: UUID | null) => void;
  disabled?: boolean;
}) {
  const { t: te } = useTranslation(EMPLOYER_NS);
  const fb = useFeedback();
  const [busy, setBusy] = useState(false);
  const [state, setState] = useState<'idle' | 'scanning' | 'pending' | 'infected'>('idle');

  const upload = async (file: File) => {
    setBusy(true);
    setState('idle');
    try {
      let doc = await documentsApi.upload({ file, documentTypeCode, ownerEntityId: legalEntityId, legalEntityId });
      if (doc.status === 'PENDING_SCAN') setState('scanning');
      // the scan should take under a minute (US-CORE-100); ask again until it has a verdict
      for (let i = 0; doc.status === 'PENDING_SCAN' && i < SCAN_POLLS; i++) {
        if (i > 0) await new Promise((r) => setTimeout(r, SCAN_POLL_MS));
        doc = await documentsApi.get(doc.id);
      }
      if (doc.status === 'ACTIVE') {
        setState('idle');
        onChange?.(doc.id);
      } else if (doc.status === 'QUARANTINED') {
        setState('infected');
      } else {
        setState('pending');
      }
    } catch (e) {
      setState('idle');
      fb.failed(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space direction="vertical" size={4} style={{ width: '100%' }} data-testid={`rep-doc-${documentTypeCode}`}>
      {value ? <DocumentRef id={value} /> : null}
      {state === 'scanning' ? <Alert type="info" showIcon message={te('legalEntity.repDocs.scanning')} /> : null}
      {state === 'pending' ? <Alert type="warning" showIcon message={te('legalEntity.repDocs.scanPending')} /> : null}
      {state === 'infected' ? <Alert type="error" showIcon message={te('legalEntity.repDocs.infected')} /> : null}
      {disabled ? null : (
        <Space wrap>
          <Upload
            accept={ACCEPT[documentTypeCode]}
            showUploadList={false}
            beforeUpload={(file) => {
              void upload(file as File);
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} loading={busy}>
              {value ? te('legalEntity.repDocs.replace') : te('legalEntity.repDocs.upload')}
            </Button>
          </Upload>
          {value ? (
            <Button icon={<DeleteOutlined />} onClick={() => onChange?.(null)} disabled={busy}>
              {te('legalEntity.repDocs.remove')}
            </Button>
          ) : null}
        </Space>
      )}
    </Space>
  );
}
