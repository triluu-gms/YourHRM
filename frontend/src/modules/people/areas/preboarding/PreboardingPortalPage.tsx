import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Checkbox, Input, List, Space, Tag, Typography, Upload } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatDate } from '@/shared/format';
import { PortalError, portalApi, type PortalItem, type PortalView } from './api';
import { PREBOARDING_NS } from './i18n';

/** The token from the URL fragment (`/preboarding#<token>`): fragments are never sent to servers or logged. */
function tokenFromLocation(): string | null {
  const hash = typeof window === 'undefined' ? '' : window.location.hash;
  return hash && hash.length > 1 ? decodeURIComponent(hash.slice(1)) : null;
}

/**
 * Public pre-hire portal (BR-PPL-061): no login; the signed link opens a sliding session. The new hire fills in the
 * items, uploads scans, acknowledges the privacy notice and submits. Values typed here are shown back to their owner
 * only; P3 values come back as last 4 digits.
 */
export function PreboardingPortalPage({ initialToken }: { initialToken?: string | null }) {
  const { t, i18n } = useTranslation(PREBOARDING_NS);
  const [startToken] = useState<string | null>(() => initialToken ?? tokenFromLocation());
  const session = useRef<string | null>(startToken);
  const [view, setView] = useState<PortalView | null>(null);
  const [error, setError] = useState<string | null>(startToken ? null : 'noToken');
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState(false);

  const run = async (op: (token: string) => Promise<PortalView>) => {
    if (!session.current) return;
    setBusy(true);
    try {
      const v = await op(session.current);
      session.current = v.session;
      setView(v);
      setError(null);
    } catch (e) {
      const code = e instanceof PortalError ? e.code : 'generic';
      setError(code === 'portal-link-invalid' || code === 'portal-session-expired' ? 'invalid' : code);
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    void run((token) => portalApi.open(token));
  }, []);

  const name = (i: PortalItem) => (i18n.language.startsWith('en') ? i.nameEn : i.nameVi);
  const errorText = error
    ? error === 'invalid' || error === 'noToken'
      ? t(`portal.${error}`)
      : t(`errors.${error}`, { defaultValue: error })
    : null;

  return (
    <div style={{ maxWidth: 760, margin: '24px auto', padding: 16 }}>
      <Typography.Title level={3}>{t('portal.title')}</Typography.Title>
      {errorText ? <Alert type="error" showIcon message={errorText} style={{ marginBottom: 16 }} /> : null}
      {view ? (
        <>
          <Typography.Paragraph>
            {t('portal.welcome', { name: view.employeeName, date: formatDate(view.hireDate) })}
          </Typography.Paragraph>
          {view.status === 'SUBMITTED' ? (
            <Alert type="success" showIcon message={t('portal.submitted')} style={{ marginBottom: 16 }} />
          ) : null}
          <List
            dataSource={view.items}
            renderItem={(item) => (
              <List.Item key={item.code}>
                <Card size="small" style={{ width: '100%' }} title={name(item)} extra={<Tag>{t(`status.${item.status}`)}</Tag>}>
                  {item.rejectionReason && item.status === 'REJECTED' ? (
                    <Alert type="warning" message={item.rejectionReason} style={{ marginBottom: 8 }} />
                  ) : null}
                  {item.kind === 'TEXT' || item.kind === 'SENSITIVE' ? (
                    <Space.Compact style={{ width: '100%' }}>
                      <Input
                        aria-label={name(item)}
                        disabled={!item.editable}
                        placeholder={item.valueLast4 ? `••••${item.valueLast4}` : undefined}
                        value={drafts[item.code] ?? item.value ?? ''}
                        onChange={(e) => setDrafts({ ...drafts, [item.code]: e.target.value })}
                      />
                      <Button
                        disabled={!item.editable || !(drafts[item.code] ?? '').trim()}
                        loading={busy}
                        onClick={() => void run((token) => portalApi.value(token, item.code, drafts[item.code]))}
                      >
                        {t('portal.save')}
                      </Button>
                    </Space.Compact>
                  ) : null}
                  {item.kind === 'CONSENT' ? (
                    <Checkbox
                      disabled={!item.editable}
                      checked={item.status !== 'PENDING' && item.status !== 'REJECTED'}
                      onChange={(e) => e.target.checked && void run((token) => portalApi.value(token, item.code, undefined, true))}
                    >
                      {t('portal.agree')}
                    </Checkbox>
                  ) : null}
                  {item.kind === 'DOCUMENT' ? (
                    <Space>
                      <Upload
                        showUploadList={false}
                        disabled={!item.editable}
                        beforeUpload={(file) => {
                          void run((token) => portalApi.document(token, item.code, file));
                          return false;
                        }}
                      >
                        <Button disabled={!item.editable}>{t('portal.upload')}</Button>
                      </Upload>
                      {item.hasDocument ? <Typography.Text type="success">{t('document')}</Typography.Text> : null}
                    </Space>
                  ) : null}
                  {item.mandatory ? (
                    <Typography.Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
                      {t('mandatory')}
                    </Typography.Text>
                  ) : null}
                </Card>
              </List.Item>
            )}
          />
          {view.status === 'OPEN' ? (
            <Button type="primary" loading={busy} onClick={() => void run((token) => portalApi.submit(token))}>
              {t('portal.submit')}
            </Button>
          ) : null}
        </>
      ) : null}
    </div>
  );
}
