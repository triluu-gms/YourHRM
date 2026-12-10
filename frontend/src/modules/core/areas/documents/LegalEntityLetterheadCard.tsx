import { useState } from 'react';
import { Alert, Button, Card, Col, Image, Row, Space, Tag, Typography, Upload } from 'antd';
import { EyeOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, ProblemAlert, useFeedback } from '@/shared/components';
import { CorePermissions as P } from '../../permissions';
import { documentsApi, type DocumentView } from './api';
import { useDocument, useDownloadLink, useInlineFileUrl, useLetterhead, useSetLetterhead } from './queries';
import { DOCUMENTS_NS } from './i18n';

type Slot = 'letterhead' | 'seal';
const TYPE_OF: Record<Slot, string> = { letterhead: 'LE_LETTERHEAD', seal: 'LE_SEAL' };
const IMAGE_ACCEPT = '.png,.jpg,.jpeg';
const SCAN_POLLS = 30;
const SCAN_POLL_MS = 2_000;

/**
 * The legal entity's letterhead and company seal images (BR-CORE-002 / BR-CORE-102), used by every document template
 * through `le.letterhead` / `le.seal`. An image is uploaded as an `LE_LETTERHEAD` / `LE_SEAL` document of the legal
 * entity and assigned once its antivirus scan is clean (the server refuses anything else). The seal is RESTRICTED:
 * it is never shown inline, every view is an audited download.
 */
export function LegalEntityLetterheadCard({ legalEntityId, readOnly = false }: { legalEntityId: UUID; readOnly?: boolean }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const current = useLetterhead(legalEntityId);
  const canUpdate = usePermission(P.LEGAL_ENTITY_UPDATE) && !readOnly;

  return (
    <Card title={t('letterhead.title')} style={{ marginBottom: 16 }}>
      <Typography.Paragraph type="secondary">{t('letterhead.hint')}</Typography.Paragraph>
      {current.error ? <ProblemAlert error={current.error} /> : null}
      <Row gutter={[24, 16]}>
        {(['letterhead', 'seal'] as const).map((slot) => (
          <Col key={slot} xs={24} md={12}>
            <SlotView
              slot={slot}
              legalEntityId={legalEntityId}
              letterheadId={current.data?.letterheadDocumentId ?? null}
              sealId={current.data?.sealDocumentId ?? null}
              canUpdate={canUpdate}
            />
          </Col>
        ))}
      </Row>
    </Card>
  );
}

function SlotView({
  slot,
  legalEntityId,
  letterheadId,
  sealId,
  canUpdate,
}: {
  slot: Slot;
  legalEntityId: UUID;
  letterheadId: UUID | null;
  sealId: UUID | null;
  canUpdate: boolean;
}) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const assignedId = slot === 'letterhead' ? letterheadId : sealId;
  const assigned = useDocument(assignedId);
  const set = useSetLetterhead(legalEntityId);
  const link = useDownloadLink();
  const [uploading, setUploading] = useState(false);
  /** Uploaded, waiting for a clean scan before it can be assigned (the server refuses an unscanned image). */
  const [scanning, setScanning] = useState(false);
  const [infected, setInfected] = useState(false);

  const assign = async (documentId: UUID | null) => {
    try {
      await set.mutateAsync({
        letterheadDocumentId: slot === 'letterhead' ? documentId : letterheadId,
        sealDocumentId: slot === 'seal' ? documentId : sealId,
      });
      fb.done(t('letterhead.assigned'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const upload = async (file: File) => {
    setUploading(true);
    setInfected(false);
    try {
      let doc = await documentsApi.upload({
        file,
        documentTypeCode: TYPE_OF[slot],
        ownerEntityId: legalEntityId,
        legalEntityId,
      });
      setScanning(doc.status === 'PENDING_SCAN');
      // the scan should take under a minute (US-CORE-100); ask again until it has a verdict
      for (let i = 0; doc.status === 'PENDING_SCAN' && i < SCAN_POLLS; i++) {
        if (i > 0) await new Promise((r) => setTimeout(r, SCAN_POLL_MS));
        doc = await documentsApi.get(doc.id);
      }
      setScanning(false);
      if (doc.status === 'ACTIVE') await assign(doc.id);
      else if (doc.status === 'QUARANTINED') setInfected(true);
      else fb.done(t('letterhead.scanning'));
    } catch (e) {
      setScanning(false);
      fb.failed(e);
    } finally {
      setUploading(false);
    }
  };

  const view = async () => {
    if (!assignedId) return;
    try {
      const l = await link.mutateAsync({ documentId: assignedId });
      window.open(l.url, '_blank', 'noopener');
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Space direction="vertical" size={8} style={{ width: '100%' }} data-testid={`letterhead-${slot}`}>
      <Typography.Text strong>{t(`letterhead.${slot}`)}</Typography.Text>
      {assignedId ? <Preview slot={slot} document={assigned.data} /> : <Tag>{t('letterhead.none')}</Tag>}
      {slot === 'seal' && assignedId ? (
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {t('letterhead.sealRestricted')}
        </Typography.Text>
      ) : null}
      {scanning ? <Alert type="info" showIcon message={t('letterhead.scanning')} /> : null}
      {infected ? <Alert type="error" showIcon message={t('scanStatus.INFECTED')} /> : null}
      <Space wrap>
        {assignedId && slot === 'seal' ? (
          <Button icon={<EyeOutlined />} loading={link.isPending} onClick={() => void view()}>
            {t('letterhead.open')}
          </Button>
        ) : null}
        {canUpdate ? (
          <>
            <Upload
              accept={IMAGE_ACCEPT}
              showUploadList={false}
              beforeUpload={(file) => {
                void upload(file as File);
                return false;
              }}
              disabled={uploading}
            >
              <Button icon={<UploadOutlined />} loading={uploading} aria-label={`${t(`letterhead.${slot}`)}: ${t(assignedId ? 'letterhead.replace' : 'letterhead.upload')}`}>
                {t(assignedId ? 'letterhead.replace' : 'letterhead.upload')}
              </Button>
            </Upload>
            {assignedId ? (
              <ConfirmButton danger title={t('letterhead.removeConfirm')} loading={set.isPending} onConfirm={() => assign(null)}>
                {t('letterhead.remove')}
              </ConfirmButton>
            ) : null}
          </>
        ) : null}
      </Space>
    </Space>
  );
}

/** The letterhead (INTERNAL) is shown inline; the seal (RESTRICTED) only on demand, because each view is audited. */
function Preview({ slot, document }: { slot: Slot; document?: DocumentView }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const url = useInlineFileUrl(slot === 'letterhead' ? document : undefined);
  const fileName = document?.versions.at(-1)?.fileName ?? document?.title;
  if (slot === 'letterhead' && url.data?.url) {
    return <Image src={url.data.url} alt={t('letterhead.letterhead')} style={{ maxHeight: 96, maxWidth: '100%' }} />;
  }
  return <Typography.Text>{fileName ?? '…'}</Typography.Text>;
}
