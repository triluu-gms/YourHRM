import { useState } from 'react';
import { Alert, Button, Space, Typography } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useFeedback } from '@/shared/components';
import { PUBLIC_NS } from './i18n';

/** The candidate-portal URL of a signed link: the link goes in the fragment (never sent to a server, never logged). */
export function portalUrl(link: string, origin: string = typeof window === 'undefined' ? '' : window.location.origin) {
  return `${origin}/candidate-portal#${encodeURIComponent(link)}`;
}

/**
 * HR issues a candidate-portal link (PREBOARDING, INTERVIEW, OFFER or PRIVACY) and copies the URL to send it to the
 * candidate. Shown once; issuing again gives a new link.
 */
export function PortalLinkButton({ issue, label, size }: { issue: () => Promise<{ link: string }>; label?: string; size?: 'small' | 'middle' }) {
  const { t } = useTranslation(PUBLIC_NS);
  const feedback = useFeedback();
  const [url, setUrl] = useState<string | null>(null);
  const m = useMutation({ mutationFn: issue });
  return (
    <Space direction="vertical" style={{ width: url ? '100%' : undefined }}>
      <Button size={size} loading={m.isPending} onClick={() => m.mutateAsync().then((r) => setUrl(portalUrl(r.link))).catch(feedback.failed)}>
        {label ?? t('link.issue')}
      </Button>
      {url ? (
        <Alert
          type="success"
          showIcon
          message={t('link.created')}
          description={
            <Typography.Text copyable style={{ wordBreak: 'break-all' }}>
              {url}
            </Typography.Text>
          }
        />
      ) : null}
    </Space>
  );
}
