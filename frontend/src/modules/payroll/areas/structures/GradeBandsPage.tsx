import { useState } from 'react';
import { Button, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { GradeName, GradeSelect, LegalEntityName, PAY_NS, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { GradeBand } from './api';
import { useBands } from './queries';
import { BandDrawer } from './forms';
import { STRUCTURES_NS } from './i18n';

/** Pay bands per grade (US-PAY-016): min / mid / max, optionally per legal entity, effective-dated. */
export function GradeBandsPage() {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const [gradeId, setGradeId] = useState<UUID | undefined>();
  const [adding, setAdding] = useState(false);
  const bands = useBands(gradeId);

  return (
    <div>
      <PageHeader
        title={ts('band.title')}
        subTitle={ts('band.subTitle')}
        extra={
          <PermissionGate anyOf={P.COMPENSATION_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setAdding(true)}>
              {ts('band.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space>
          <GradeSelect aria-label={ts('field.grade')} placeholder={ts('field.grade')} style={{ width: 280 }} value={gradeId} onChange={setGradeId} />
        </Space>
      </PageHeader>
      <DataTable<GradeBand>
        data={bands.data}
        isLoading={bands.isLoading}
        error={bands.error}
        locale={{ emptyText: ts('band.empty') }}
        columns={[
          { title: ts('field.grade'), dataIndex: 'gradeId', render: (id: UUID) => <GradeName id={id} /> },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => (id ? <LegalEntityName id={id} /> : ts('scale.allEntities')) },
          { title: ts('band.min'), dataIndex: 'min', align: 'right', render: (v?: number | null) => formatMoney(v) },
          { title: ts('band.mid'), dataIndex: 'mid', align: 'right', render: (v?: number | null) => formatMoney(v) },
          { title: ts('band.max'), dataIndex: 'max', align: 'right', render: (v?: number | null) => formatMoney(v) },
          { title: tp('common.validity'), key: 'validity', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
        ]}
      />
      {adding ? <BandDrawer gradeId={gradeId} onClose={() => setAdding(false)} /> : null}
    </div>
  );
}
