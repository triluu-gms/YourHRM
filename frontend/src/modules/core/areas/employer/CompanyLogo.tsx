import { Button, Image, Skeleton, Space, Tag, Typography, Upload } from 'antd';
import { DeleteOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ProblemAlert, useFeedback } from '@/shared/components';
import { useCompanyLogo } from './queries';
import { formatBytes } from '../documents/api';
import { useDocument, useDocumentTypes, useInlineFileUrl, useUploadDocument } from '../documents/queries';
import '../documents/i18n';
import { EMPLOYER_NS } from './i18n';

/** `CoreDocumentTypes.COMPANY_LOGO`: a PNG or JPEG of the company profile (`core.company_group`). */
const COMPANY_LOGO = 'COMPANY_LOGO';
const COMPANY_GROUP = 'core.company_group';
/** Mirrors the backend type when the registry has not loaded yet; the backend stays authoritative. */
const FALLBACK_MEDIA = ['image/png', 'image/jpeg'];
const FALLBACK_MAX_BYTES = 1024 * 1024;

/**
 * One logo document as a picture, through the document API: the edit form's preview of a file just uploaded (not yet
 * the tenant's logo, so {@link TenantLogo} cannot show it). Shown once its antivirus scan is clean.
 */
export function CompanyLogo({ documentId, height = 64 }: { documentId: UUID; height?: number }) {
  const { t: te } = useTranslation(EMPLOYER_NS);
  const doc = useDocument(documentId);
  const url = useInlineFileUrl(doc.data);

  if (doc.isLoading || url.isLoading) return <Skeleton.Image active style={{ width: height, height }} />;
  if (doc.error || !doc.data)
    return <Typography.Text type="secondary">{te('companyGroup.logoUnavailable')}</Typography.Text>;
  if (doc.data.status === 'PENDING_SCAN')
    return <Tag color="processing">{te('companyGroup.logoScanning')}</Tag>;
  if (doc.data.status !== 'ACTIVE') return <Tag color="red">{te('companyGroup.logoRejected')}</Tag>;
  if (url.error || !url.data)
    return <Typography.Text type="secondary">{te('companyGroup.logoUnavailable')}</Typography.Text>;
  return (
    <Image
      src={url.data.url}
      alt={te('companyGroup.logo')}
      height={height}
      style={{ objectFit: 'contain', maxWidth: height * 4 }}
    />
  );
}

/**
 * The tenant's logo as every user of the tenant sees it (`GET /core/company-group/logo`, no permission needed), with
 * the scan state while it is not clean. Nothing when the tenant has no logo.
 */
export function TenantLogo({ height = 64 }: { height?: number }) {
  const { t: te } = useTranslation(EMPLOYER_NS);
  const logo = useCompanyLogo();
  if (logo.isLoading) return <Skeleton.Image active style={{ width: height, height }} />;
  const data = logo.data;
  if (logo.error || !data?.documentId) return null;
  if (data.status === 'PENDING_SCAN') return <Tag color="processing">{te('companyGroup.logoScanning')}</Tag>;
  if (data.status === 'QUARANTINED') return <Tag color="red">{te('companyGroup.logoRejected')}</Tag>;
  if (!data.url) return <Typography.Text type="secondary">{te('companyGroup.logoUnavailable')}</Typography.Text>;
  return (
    <Image src={data.url} alt={te('companyGroup.logo')} height={height} style={{ objectFit: 'contain', maxWidth: height * 4 }} />
  );
}

/**
 * Form control of the profile's logo (`value` = document id): uploads a COMPANY_LOGO document of the profile and
 * puts its id in the form, or clears it. The file is checked here for type and size to save a round trip; the
 * document service checks again, and the logo shows once the scan is clean. Saving the profile is what sets it.
 */
export function CompanyLogoField({
  companyGroupId,
  value,
  onChange,
}: {
  companyGroupId: UUID;
  value?: UUID | null;
  onChange?: (value: UUID | null) => void;
}) {
  const { t: te } = useTranslation(EMPLOYER_NS);
  const fb = useFeedback();
  const types = useDocumentTypes();
  const upload = useUploadDocument(COMPANY_GROUP, companyGroupId);
  const type = types.data?.find((x) => x.code === COMPANY_LOGO);
  const media = type?.mediaTypes.length ? type.mediaTypes : FALLBACK_MEDIA;
  const maxBytes = type?.maxSizeBytes ?? FALLBACK_MAX_BYTES;

  const onFile = async (file: File) => {
    if (!media.includes(file.type)) {
      fb.failed(new Error(te('companyGroup.logoWrongType')));
      return;
    }
    if (file.size > maxBytes) {
      fb.failed(new Error(te('companyGroup.logoTooLarge', { max: formatBytes(maxBytes) })));
      return;
    }
    try {
      const doc = await upload.mutateAsync({
        file,
        documentTypeCode: COMPANY_LOGO,
        ownerEntityId: companyGroupId,
      });
      onChange?.(doc.id);
    } catch {
      // shown by the ProblemAlert below
    }
  };

  return (
    <Space direction="vertical" size="small" style={{ width: '100%' }}>
      {value ? (
        <CompanyLogo documentId={value} />
      ) : (
        <Typography.Text type="secondary">{te('companyGroup.noLogo')}</Typography.Text>
      )}
      <Space wrap>
        <Upload
          accept={media.join(',')}
          showUploadList={false}
          beforeUpload={(file) => {
            void onFile(file);
            return false;
          }}
        >
          <Button icon={<UploadOutlined />} loading={upload.isPending}>
            {value ? te('companyGroup.replaceLogo') : te('companyGroup.uploadLogo')}
          </Button>
        </Upload>
        {value ? (
          <Button icon={<DeleteOutlined />} onClick={() => onChange?.(null)}>
            {te('companyGroup.removeLogo')}
          </Button>
        ) : null}
      </Space>
      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
        {te('companyGroup.logoHint', { max: formatBytes(maxBytes) })}
      </Typography.Text>
      <ProblemAlert error={upload.error} />
    </Space>
  );
}
