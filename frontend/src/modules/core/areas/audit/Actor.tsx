import { Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { AuditEvent } from './api';
import { shortId } from './labels';
import { AUDIT_NS } from './i18n';

/** The actor cell: the user's login, or the kind of actor (system, import, support operator). */
export function Actor({ event }: { event: AuditEvent }) {
  const { t } = useTranslation(AUDIT_NS);
  const kind = t(`actorType.${event.actorType}`, { defaultValue: event.actorType });
  return (
    <Space size={4}>
      <span>{event.actorLogin ?? (event.actorId ? shortId(event.actorId) : kind)}</span>
      {event.operatorId ? <Tag color="volcano">{t('actorType.OPERATOR')}</Tag> : null}
      {event.actorType !== 'USER' && event.actorType !== 'OPERATOR' && (event.actorLogin || event.actorId) ? <Tag>{kind}</Tag> : null}
    </Space>
  );
}
