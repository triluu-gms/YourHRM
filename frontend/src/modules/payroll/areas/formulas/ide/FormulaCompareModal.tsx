import { useState } from 'react';
import { Alert, Button, Modal, Select, Space, Typography } from 'antd';
import { useMutation } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ProblemAlert } from '@/shared/components';
import type { Formula, FormulaVersion } from '../api';
import { formulaIdeApi, type Compare } from './api';
import { FORMULA_IDE_NS } from './i18n';

const STYLE: Record<string, { background?: string; prefix: string }> = {
  EQUAL: { prefix: ' ' },
  REMOVED: { background: '#fff1f0', prefix: '−' },
  ADDED: { background: '#f6ffed', prefix: '+' },
};

/** The line diff of two versions of a formula (BR-PAY-006 version history with compare). */
export function DiffView({ diff }: { diff: Compare }) {
  const { t } = useTranslation(FORMULA_IDE_NS);
  if (diff.identical) return <Alert type="info" showIcon message={t('compare.identical')} />;
  return (
    <div>
      <Typography.Text type="secondary">{t('compare.summary', { added: diff.added, removed: diff.removed })}</Typography.Text>
      <pre data-testid="formula-diff" style={{ fontFamily: 'monospace', margin: '8px 0 0', border: '1px solid #f0f0f0', borderRadius: 4 }}>
        {diff.lines.map((l, i) => (
          <div key={i} className={`diff-${l.op.toLowerCase()}`} style={{ background: STYLE[l.op]?.background, padding: '0 8px', whiteSpace: 'pre-wrap' }}>
            <span style={{ color: '#8c8c8c', display: 'inline-block', width: 64 }}>
              {l.oldLine ?? ''}:{l.newLine ?? ''}
            </span>
            {STYLE[l.op]?.prefix} {l.text}
          </div>
        ))}
      </pre>
    </div>
  );
}

export function FormulaCompareModal({ formula, versions, onClose }: { formula: Formula; versions: FormulaVersion[]; onClose: () => void }) {
  const { t } = useTranslation(FORMULA_IDE_NS);
  const sorted = [...versions].sort((a, b) => a.versionNo - b.versionNo);
  const [from, setFrom] = useState<UUID | undefined>(sorted.length > 1 ? sorted[sorted.length - 2]?.id : undefined);
  const [to, setTo] = useState<UUID | undefined>(sorted.length > 1 ? sorted[sorted.length - 1]?.id : undefined);
  const compare = useMutation({ mutationFn: (a: { from: UUID; to: UUID }) => formulaIdeApi.compare(formula.id, a.from, a.to) });
  const options = sorted.map((v) => ({ value: v.id, label: `v${v.versionNo} (${v.status})` }));
  return (
    <Modal open width={760} title={t('compare.title', { code: formula.code })} onCancel={onClose} footer={null} destroyOnHidden>
      {sorted.length < 2 ? (
        <Alert type="info" showIcon message={t('compare.needTwo')} />
      ) : (
        <>
          <Space wrap style={{ marginBottom: 12 }}>
            <span>{t('compare.from')}</span>
            <Select aria-label={t('compare.from')} style={{ width: 160 }} value={from} onChange={setFrom} options={options} />
            <span>{t('compare.to')}</span>
            <Select aria-label={t('compare.to')} style={{ width: 160 }} value={to} onChange={setTo} options={options} />
            <Button type="primary" disabled={!from || !to} loading={compare.isPending} onClick={() => from && to && compare.mutate({ from, to })}>
              {t('compare.run')}
            </Button>
          </Space>
          {compare.error ? <ProblemAlert error={compare.error} /> : null}
          {compare.data ? <DiffView diff={compare.data} /> : null}
        </>
      )}
    </Modal>
  );
}
