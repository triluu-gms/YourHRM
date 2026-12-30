import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Descriptions, Empty, Input, List, Select, Space, Tabs, Tag, Typography, Upload } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import {
  PORTAL_SESSION_GONE,
  portalApi,
  PublicApiError,
  type OfferResponse,
  type PortalConsent,
  type PortalInterview,
  type PortalItem,
  type PortalOffer,
  type PortalSession,
} from './api';
import { PUBLIC_NS } from './i18n';
import { isEn, PublicFrame, useErrorText } from './components';

/** The link from the URL fragment (`/candidate-portal#<token>`): a fragment is never sent to a server or logged. */
function tokenFromLocation(): string | null {
  const hash = typeof window === 'undefined' ? '' : window.location.hash;
  return hash && hash.length > 1 ? decodeURIComponent(hash.slice(1)) : null;
}

/**
 * The portal session: the signed link, then the session token each answer brings (sliding idle timeout). `fetch`
 * runs a portal call with the current token and keeps the next one (for queries); `act` does the same for a button
 * and reports the error on the page.
 */
interface Portal {
  fetch: <T extends { session: string }>(op: (token: string) => Promise<T>) => Promise<T>;
  act: <T extends { session: string }>(op: (token: string) => Promise<T>) => Promise<T | null>;
  busy: boolean;
}

function usePortal(start: string | null, onError: (e: unknown) => void): Portal {
  const session = useRef<string | null>(start);
  const [busy, setBusy] = useState(false);
  const fetchWith = async <T extends { session: string }>(op: (token: string) => Promise<T>): Promise<T> => {
    if (!session.current) throw new PublicApiError(401, 'portal-link-invalid');
    const r = await op(session.current);
    session.current = r.session;
    return r;
  };
  const act = async <T extends { session: string }>(op: (token: string) => Promise<T>): Promise<T | null> => {
    setBusy(true);
    try {
      return await fetchWith(op);
    } catch (e) {
      onError(e);
      return null;
    } finally {
      setBusy(false);
    }
  };
  return { fetch: fetchWith, act, busy };
}

const isGone = (e: unknown) => e instanceof PublicApiError && PORTAL_SESSION_GONE.includes(e.code);

/** Error of a portal call: "open the link again" for an expired / revoked session, else the problem message. */
function PortalAlert({ error }: { error: unknown }) {
  const { t } = useTranslation(PUBLIC_NS);
  const errorText = useErrorText();
  if (!error) return null;
  return <Alert type={isGone(error) ? 'warning' : 'error'} showIcon message={isGone(error) ? t('portal.invalid') : errorText(error)} style={{ marginBottom: 16 }} />;
}

/**
 * Candidate portal (C25 stand-in; BR-REC-034 interview slots, BR-REC-046 offer answer, BR-REC-048 pre-boarding,
 * BR-REC-059 consents; NFR-REC-011): no login. The signed link of the e-mail opens a session; every answer carries
 * the next session token (single tenant, signed, 30-minute idle timeout, enforced by the server). The tabs follow
 * the link's purpose; the privacy tab is always there.
 */
export function CandidatePortalPage({ initialToken }: { initialToken?: string | null }) {
  const { t } = useTranslation(PUBLIC_NS);
  const [startToken] = useState<string | null>(() => initialToken ?? tokenFromLocation());
  const [actionError, setActionError] = useState<unknown>(null);
  const portal = usePortal(startToken, setActionError);
  const opened = useQuery({
    queryKey: ['rec-portal', 'open'],
    queryFn: () => portal.fetch((token) => portalApi.open(token)),
    enabled: !!startToken,
    retry: false,
    staleTime: Infinity,
    gcTime: 0,
  });

  useEffect(() => {
    // once read, the link leaves the address bar and the history (screenshots, shared screens)
    if (startToken && typeof window !== 'undefined' && window.history?.replaceState) {
      window.history.replaceState(null, '', window.location.pathname);
    }
  }, [startToken]);

  const view = opened.data;
  const tabs = [];
  if (view?.purpose === 'PREBOARDING') {
    tabs.push({ key: 'preboarding', label: t('portal.tabs.preboarding'), children: <PreboardingTab start={view} portal={portal} /> });
  }
  if (view?.purpose === 'INTERVIEW') {
    tabs.push({ key: 'interviews', label: t('portal.tabs.interviews'), children: <InterviewsTab portal={portal} /> });
  }
  if (view?.purpose === 'OFFER') {
    tabs.push({ key: 'offer', label: t('portal.tabs.offer'), children: <OfferTab portal={portal} /> });
  }
  if (view) tabs.push({ key: 'privacy', label: t('portal.tabs.privacy'), children: <PrivacyTab portal={portal} /> });

  return (
    <PublicFrame title={t('portal.title')}>
      <Typography.Title level={1} style={{ fontSize: 26 }}>
        {t('portal.title')}
      </Typography.Title>
      {!startToken ? <Alert type="warning" showIcon message={t('portal.noToken')} /> : null}
      <PortalAlert error={opened.error ?? actionError} />
      {view && !isGone(actionError) ? (
        <>
          <Typography.Paragraph type="secondary">{t('portal.idleHint')}</Typography.Paragraph>
          <Tabs items={tabs} destroyOnHidden />
        </>
      ) : null}
    </PublicFrame>
  );
}

// ------------------------------------------------------------------------------------------------ pre-boarding

function PreboardingTab({ start, portal }: { start: PortalSession; portal: Portal }) {
  const { busy } = portal;
  const { t, i18n } = useTranslation(PUBLIC_NS);
  const [view, setView] = useState<PortalSession>(start);
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const name = (i: PortalItem) => (isEn(i18n.language) && i.nameEn ? i.nameEn : i.nameVi);

  const save = (code: string) =>
    portal.act((token) => portalApi.submitItem(token, code, drafts[code] ?? '')).then((v) => {
      if (v) {
        setView(v);
        setDrafts((d) => ({ ...d, [code]: '' }));
      }
    });
  const upload = (code: string, file: File) =>
    portal.act((token) => portalApi.uploadScan(token, code, file)).then((r) =>
      r ? portal.act((token) => portalApi.open(token)).then((v) => v && setView(v)) : undefined,
    );

  return (
    <>
      <Alert type="info" showIcon message={t('portal.preboarding.scansOnly')} style={{ marginBottom: 16 }} />
      {view.preboardingStatus ? <Typography.Paragraph>{t('portal.preboarding.status', { status: view.preboardingStatus })}</Typography.Paragraph> : null}
      <List
        dataSource={view.items}
        renderItem={(i) => (
          <List.Item key={i.code}>
            <Card size="small" style={{ width: '100%' }} title={name(i)} extra={<Tag>{i.status}</Tag>}>
              <Space direction="vertical" style={{ width: '100%' }}>
                {i.mandatory ? <Tag color="red">{t('portal.preboarding.mandatory')}</Tag> : null}
                {i.rejectionReason ? <Alert type="warning" message={t('portal.preboarding.rejected', { reason: i.rejectionReason })} /> : null}
                {i.hasValue ? <Typography.Text>{i.valueLast4 ? t('portal.preboarding.last4', { last4: i.valueLast4 }) : t('portal.preboarding.saved')}</Typography.Text> : null}
                {i.hasDocument ? <Typography.Text>{t('portal.preboarding.hasDocument')}</Typography.Text> : null}
                {i.status !== 'VERIFIED' && i.status !== 'WAIVED' ? (
                  <Space wrap>
                    {i.valueKind !== 'NONE' ? (
                      <>
                        <Input
                          aria-label={`${name(i)} – ${t('portal.preboarding.value')}`}
                          value={drafts[i.code] ?? ''}
                          onChange={(e) => setDrafts((d) => ({ ...d, [i.code]: e.target.value }))}
                          style={{ minWidth: 220 }}
                        />
                        <Button disabled={busy || !drafts[i.code]} onClick={() => void save(i.code)}>
                          {t('portal.preboarding.save')}
                        </Button>
                      </>
                    ) : null}
                    {i.requiresDocument ? (
                      <Upload
                        showUploadList={false}
                        accept=".pdf,.jpg,.jpeg,.png"
                        beforeUpload={(file) => {
                          void upload(i.code, file);
                          return false;
                        }}
                      >
                        <Button disabled={busy}>{t('portal.preboarding.upload')}</Button>
                      </Upload>
                    ) : null}
                  </Space>
                ) : null}
              </Space>
            </Card>
          </List.Item>
        )}
      />
    </>
  );
}

// ------------------------------------------------------------------------------------------------ interviews

function InterviewsTab({ portal }: { portal: Portal }) {
  const { t } = useTranslation(PUBLIC_NS);
  const { busy } = portal;
  const q = useQuery({ queryKey: ['rec-portal', 'interviews'], queryFn: () => portal.fetch((token) => portalApi.interviews(token)), retry: false, gcTime: 0 });
  const [changed, setChanged] = useState<Record<string, PortalInterview>>({});
  const pick = (id: string, start: string) =>
    portal.act((token) => portalApi.selectSlot(token, id, start)).then((r) => {
      if (r) setChanged((c) => ({ ...c, [id]: r.interview }));
    });
  if (q.error) return <PortalAlert error={q.error} />;
  if (!q.data) return null;
  const items = q.data.interviews.map((x) => changed[x.id] ?? x);
  if (items.length === 0) return <Empty description={t('portal.interviews.empty')} />;
  return (
    <List
      dataSource={items}
      renderItem={(iv) => (
        <List.Item key={iv.id}>
          <Card size="small" style={{ width: '100%' }} title={`${iv.openingTitle ?? ''} · ${t('portal.interviews.round', { round: iv.roundNo })}`}>
            {iv.scheduledStartAt ? (
              <Typography.Paragraph>
                {t('portal.interviews.scheduled', { start: formatDateTime(iv.scheduledStartAt), end: formatDateTime(iv.scheduledEndAt) })}
              </Typography.Paragraph>
            ) : null}
            {iv.locationText ? <Typography.Paragraph>{`${t('portal.interviews.where')}: ${iv.locationText}`}</Typography.Paragraph> : null}
            {iv.meetingUrl ? (
              <Typography.Paragraph>
                <a href={iv.meetingUrl} target="_blank" rel="noreferrer noopener">
                  {t('portal.interviews.link')}
                </a>
              </Typography.Paragraph>
            ) : null}
            {iv.status === 'PROPOSED' ? (
              <Space direction="vertical">
                {iv.proposedSlots.map((s) => (
                  <Button key={s.start} disabled={busy} onClick={() => void pick(iv.id, s.start)}>
                    {`${t('portal.interviews.pick')}: ${formatDateTime(s.start)} – ${formatDateTime(s.end)}`}
                  </Button>
                ))}
              </Space>
            ) : null}
          </Card>
        </List.Item>
      )}
    />
  );
}

// ------------------------------------------------------------------------------------------------ offer

/** The five fixed decline reasons (REC-P2C-05); OTHER needs a comment of 1..500 characters. */
const DECLINE_REASONS = ['SALARY', 'OTHER_OFFER', 'LOCATION', 'PERSONAL', 'OTHER'];
const OTHER_NOTE_MAX = 500;

function OfferTab({ portal }: { portal: Portal }) {
  const { t } = useTranslation(PUBLIC_NS);
  const { busy } = portal;
  const q = useQuery({ queryKey: ['rec-portal', 'offer'], queryFn: () => portal.fetch((token) => portalApi.offer(token)), retry: false, gcTime: 0 });
  const [answered, setAnswered] = useState<PortalOffer | null>(null);
  const [reason, setReason] = useState<string | undefined>();
  const [comment, setComment] = useState('');
  if (q.error) return <PortalAlert error={q.error} />;
  if (!q.data) return null;
  const offer = answered ?? q.data.offer;
  if (!offer) return <Empty description={t('portal.offer.empty')} />;
  const answer = (response: OfferResponse) =>
    portal
      .act((token) => portalApi.respond(token, offer.id, response, response === 'DECLINE' ? reason : null, comment || null))
      .then((r) => r?.offer && setAnswered(r.offer));
  const open = offer.status === 'SENT';
  const otherNoteMissing = reason === 'OTHER' && (comment.trim() === '' || comment.trim().length > OTHER_NOTE_MAX);
  return (
    <Card size="small" title={`${offer.openingTitle ?? ''} · ${t('portal.offer.version', { version: offer.offerVersion })}`}>
      <Descriptions column={1} size="small">
        <Descriptions.Item label={t('portal.offer.start')}>{formatDate(offer.startDate)}</Descriptions.Item>
        <Descriptions.Item label={t('portal.offer.salary')}>
          {formatMoney(offer.salaryBasis === 'NET' ? offer.agreedNetAmount : offer.baseSalaryAmount, offer.currencyCode)}{' '}
          ({offer.salaryBasis === 'NET' ? t('portal.offer.basisNet') : t('portal.offer.basisGross')})
        </Descriptions.Item>
        {offer.probationDays ? (
          <Descriptions.Item label={t('portal.offer.probation')}>{t('portal.offer.probationDays', { days: offer.probationDays })}</Descriptions.Item>
        ) : null}
        {offer.allowances.length > 0 ? (
          <Descriptions.Item label={t('portal.offer.allowances')}>
            {offer.allowances.map((a) => `${a.componentCode}: ${formatMoney(a.amount, offer.currencyCode)}`).join('; ')}
          </Descriptions.Item>
        ) : null}
        {offer.benefits.length > 0 ? <Descriptions.Item label={t('portal.offer.benefits')}>{offer.benefits.join('; ')}</Descriptions.Item> : null}
        {offer.expiresOn ? <Descriptions.Item label={t('portal.offer.expires')}>{formatDate(offer.expiresOn)}</Descriptions.Item> : null}
      </Descriptions>
      {open ? (
        <Space direction="vertical" style={{ width: '100%', marginTop: 16 }}>
          <Input.TextArea aria-label={t('portal.offer.comment')} placeholder={t('portal.offer.comment')} maxLength={reason === 'OTHER' ? OTHER_NOTE_MAX : 2000} value={comment} onChange={(e) => setComment(e.target.value)} />
          <Select
            aria-label={t('portal.offer.reason')}
            placeholder={t('portal.offer.reason')}
            allowClear
            value={reason}
            onChange={setReason}
            options={DECLINE_REASONS.map((r) => ({ value: r, label: t(`portal.offer.reasons.${r}`) }))}
            style={{ maxWidth: 320 }}
          />
          {otherNoteMissing ? <Typography.Text type="secondary">{t('portal.offer.otherNoteRequired')}</Typography.Text> : null}
          <Space wrap>
            <Button type="primary" disabled={busy} onClick={() => void answer('ACCEPT')}>
              {t('portal.offer.accept')}
            </Button>
            <Button disabled={busy} onClick={() => void answer('REQUEST_CHANGE')}>
              {t('portal.offer.requestChange')}
            </Button>
            <Button danger disabled={busy || !reason || otherNoteMissing} onClick={() => void answer('DECLINE')}>
              {t('portal.offer.decline')}
            </Button>
          </Space>
        </Space>
      ) : (
        <Alert type="info" message={t('portal.offer.answered', { status: offer.status })} style={{ marginTop: 16 }} />
      )}
    </Card>
  );
}

// ------------------------------------------------------------------------------------------------ privacy

function PrivacyTab({ portal }: { portal: Portal }) {
  const { t, i18n } = useTranslation(PUBLIC_NS);
  const en = isEn(i18n.language);
  const { busy } = portal;
  const q = useQuery({ queryKey: ['rec-portal', 'consents'], queryFn: () => portal.fetch((token) => portalApi.consents(token)), retry: false, gcTime: 0 });
  const [updated, setUpdated] = useState<PortalConsent[] | null>(null);
  const decide = (c: PortalConsent, consent: boolean) =>
    portal.act((token) => portalApi.decide(token, c.purpose, consent, c.noticeVersion)).then((r) => r && setUpdated(r.consents));
  if (q.error) return <PortalAlert error={q.error} />;
  if (!q.data) return null;
  const items = updated ?? q.data.consents;
  const changed = updated !== null;
  return (
    <>
      <Typography.Paragraph>{t('portal.privacy.intro')}</Typography.Paragraph>
      {changed ? <Alert type="success" showIcon message={t('portal.privacy.changed')} style={{ marginBottom: 16 }} /> : null}
      <List
        dataSource={items}
        renderItem={(c) => (
          <List.Item key={c.purpose}>
            <Card
              size="small"
              style={{ width: '100%' }}
              title={t(`portal.privacy.${c.purpose}`, { defaultValue: c.purpose })}
              extra={<Tag color={c.consented ? 'green' : 'default'}>{c.consented ? t('portal.privacy.given') : t('portal.privacy.notGiven')}</Tag>}
            >
              {c.bodyVi ? (
                <details>
                  <summary style={{ cursor: 'pointer' }}>{(en && c.titleEn) || c.titleVi}</summary>
                  <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{(en && c.bodyEn) || c.bodyVi}</Typography.Paragraph>
                </details>
              ) : (
                <Typography.Text type="secondary">{t('portal.privacy.noNotice')}</Typography.Text>
              )}
              <Space style={{ marginTop: 8 }} wrap>
                {c.consented ? (
                  <>
                    <Button disabled={busy} onClick={() => void decide(c, false)}>
                      {t('portal.privacy.withdraw')}
                    </Button>
                    <Typography.Text type="secondary">{t('portal.privacy.withdrawNote')}</Typography.Text>
                  </>
                ) : c.purpose === 'TALENT_POOL' && c.noticeVersion ? (
                  <Button type="primary" disabled={busy} onClick={() => void decide(c, true)}>
                    {t('portal.privacy.give')}
                  </Button>
                ) : null}
              </Space>
            </Card>
          </List.Item>
        )}
      />
    </>
  );
}
