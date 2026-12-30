import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Input, Result, Skeleton, Space, Typography } from 'antd';
import { CheckOutlined, CloseOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { changeLanguage } from '@/shared/i18n';
import { formatDateTime, localizedName } from '@/shared/format';
import { WORKFLOW_NS } from './i18n';

/** `WorkflowLinkService.LinkView`: nothing sensitive, only what the e-mail already said. */
export interface LinkView {
  processNameVi: string;
  processNameEn?: string | null;
  stepNameVi: string;
  stepNameEn?: string | null;
  requesterName?: string | null;
  submittedAt?: string | null;
  expiresAt: string;
  state: 'PENDING' | 'DECIDED' | string;
  actions: ('APPROVE' | 'REJECT')[];
  locale?: string | null;
}

const BASE = '/api/v1/core/workflow-links';
/** Secondary text colour with AA contrast on white. */
const DT = { color: 'rgba(0, 0, 0, 0.65)', fontSize: 13 };

/**
 * The link endpoints are called without a session (the signed one-time token authenticates), so the app's `http`
 * client is not used: a 401 there means "invalid link", not "sign in again".
 */
async function call<T>(path: string, body: unknown): Promise<T> {
  const response = await fetch(`${BASE}/${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'application/json, application/problem+json' },
    body: JSON.stringify(body),
    credentials: 'omit',
  });
  if (!response.ok) {
    let code = `http-${response.status}`;
    try {
      code = ((await response.json()) as { code?: string }).code ?? code;
    } catch {
      /* keep the status code */
    }
    throw new LinkError(code);
  }
  return (await response.json()) as T;
}

export class LinkError extends Error {
  constructor(readonly code: string) {
    super(code);
  }
}

/** The token travels in the URL fragment (`/approval-link#<token>`), so it never reaches a server log or a Referer. */
export function tokenFromHash(hash: string): string | null {
  const token = decodeURIComponent(hash.replace(/^#/, '')).trim();
  return /^[A-Za-z0-9_.=-]{20,400}$/.test(token) ? token : null;
}

/**
 * Approve or reject from an e-mail without signing in (BR-CORE-059, NFR-CORE-012): a single, mobile-first page
 * with large targets, the decision announced to screen readers, and no request details beyond the e-mail's.
 */
export function ApprovalLinkPage() {
  const { t, i18n } = useTranslation(WORKFLOW_NS);
  const [token] = useState(() => tokenFromHash(window.location.hash));
  const [view, setView] = useState<LinkView | null>(null);
  const [error, setError] = useState<string | null>(token ? null : 'action-link-invalid');
  const [loading, setLoading] = useState(!!token);
  const [busy, setBusy] = useState<'APPROVE' | 'REJECT' | null>(null);
  const [rejecting, setRejecting] = useState(false);
  const [comment, setComment] = useState('');
  const [commentError, setCommentError] = useState(false);
  const [done, setDone] = useState<'APPROVE' | 'REJECT' | null>(null);
  const status = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!token) return;
    // the fragment is no longer needed in the address bar once read
    window.history.replaceState(null, '', window.location.pathname);
    call<LinkView>('open', { token })
      .then((v) => {
        setView(v);
        if (v.locale) void changeLanguage(v.locale.startsWith('en') ? 'en' : 'vi');
      })
      .catch((e: unknown) => setError(e instanceof LinkError ? e.code : 'http-500'))
      .finally(() => setLoading(false));
  }, [token]);

  useEffect(() => {
    if (done || error) status.current?.focus();
  }, [done, error]);

  const act = async (action: 'APPROVE' | 'REJECT') => {
    if (!token) return;
    if (action === 'REJECT' && !comment.trim()) {
      setCommentError(true);
      return;
    }
    setBusy(action);
    try {
      const v = await call<LinkView>('act', { token, action, comment: comment.trim() || null });
      setView(v);
      setDone(action);
    } catch (e) {
      setError(e instanceof LinkError ? e.code : 'http-500');
    } finally {
      setBusy(null);
    }
  };

  const name = (vi: string, en?: string | null) => localizedName({ nameVi: vi, nameEn: en }, i18n.language) || vi;

  let body;
  if (loading) {
    body = <Skeleton active />;
  } else if (done) {
    body = (
      <Result
        status="success"
        title={done === 'APPROVE' ? t('link.approved') : t('link.rejected')}
        subTitle={t('link.doneHint')}
      />
    );
  } else if (error) {
    body = (
      <Result
        status={error === 'step-up-required' ? 'warning' : 'error'}
        title={t(`link.error.${error}`, { defaultValue: t('link.error.generic') })}
        subTitle={t('link.openInApp')}
        extra={
          <Button type="primary" href="/core/workflow/tasks" size="large">
            {t('link.signIn')}
          </Button>
        }
      />
    );
  } else if (view) {
    const decided = view.state !== 'PENDING' || view.actions.length === 0;
    body = (
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <dl style={{ margin: 0 }}>
          <dt style={DT}>{t('link.process')}</dt>
          <dd style={{ margin: '0 0 8px', fontSize: 18, fontWeight: 600 }}>{name(view.processNameVi, view.processNameEn)}</dd>
          <dt style={DT}>{t('link.step')}</dt>
          <dd style={{ margin: '0 0 8px' }}>{name(view.stepNameVi, view.stepNameEn)}</dd>
          {view.requesterName ? (
            <>
              <dt style={DT}>{t('link.requester')}</dt>
              <dd style={{ margin: '0 0 8px' }}>{view.requesterName}</dd>
            </>
          ) : null}
          {view.submittedAt ? (
            <>
              <dt style={DT}>{t('link.submittedAt')}</dt>
              <dd style={{ margin: '0 0 8px' }}>{formatDateTime(view.submittedAt)}</dd>
            </>
          ) : null}
        </dl>
        {decided ? (
          <Alert type="info" showIcon message={t('link.alreadyDecided')} />
        ) : (
          <>
            <Typography.Text type="secondary">{t('link.expires', { at: formatDateTime(view.expiresAt) })}</Typography.Text>
            {rejecting ? (
              <div>
                <label htmlFor="link-comment" style={{ display: 'block', marginBottom: 4, fontWeight: 500 }}>
                  {t('link.reason')}
                </label>
                <Input.TextArea
                  id="link-comment"
                  rows={3}
                  maxLength={4000}
                  value={comment}
                  status={commentError ? 'error' : undefined}
                  aria-invalid={commentError}
                  aria-describedby={commentError ? 'link-comment-error' : undefined}
                  onChange={(e) => {
                    setComment(e.target.value);
                    setCommentError(false);
                  }}
                />
                {commentError ? (
                  <Typography.Text type="danger" id="link-comment-error" role="alert">
                    {t('link.reasonRequired')}
                  </Typography.Text>
                ) : null}
              </div>
            ) : null}
            <Space direction="vertical" size={12} style={{ width: '100%' }}>
              {!rejecting ? (
                <Button
                  type="primary"
                  size="large"
                  block
                  icon={<CheckOutlined />}
                  loading={busy === 'APPROVE'}
                  disabled={busy !== null}
                  onClick={() => void act('APPROVE')}
                  style={{ minHeight: 48 }}
                >
                  {t('link.approve')}
                </Button>
              ) : null}
              <Button
                danger
                size="large"
                block
                icon={<CloseOutlined />}
                loading={busy === 'REJECT'}
                disabled={busy !== null}
                onClick={() => (rejecting ? void act('REJECT') : setRejecting(true))}
                style={{ minHeight: 48 }}
              >
                {rejecting ? t('link.confirmReject') : t('link.reject')}
              </Button>
              {rejecting ? (
                <Button size="large" block onClick={() => setRejecting(false)} style={{ minHeight: 48 }}>
                  {t('link.back')}
                </Button>
              ) : null}
            </Space>
          </>
        )}
      </Space>
    );
  }

  return (
    <main style={{ minHeight: '100vh', display: 'grid', placeItems: 'center', padding: 16, background: '#f5f7fa' }}>
      <Card style={{ width: '100%', maxWidth: 480 }} title={<h1 style={{ fontSize: 20, margin: 0 }}>{t('link.title')}</h1>}>
        <div ref={status} tabIndex={-1} aria-live="polite" style={{ outline: 'none' }}>
          {body}
        </div>
      </Card>
    </main>
  );
}
