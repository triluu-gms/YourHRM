-- saas: transfer of a tenant's ownership (BR-SAAS-020, Phase 2).
--   * saas.ownership_transfer [T]: OWNER_INITIATED (the current Tenant Owner names an active user of the tenant, who
--     accepts; both with step-up) or VENDOR_VERIFIED (the owner cannot be reached: a commercial admin records the
--     documents proving legal authority and another operator approves, four eyes). One open transfer per tenant.
--     Completing moves Core's TENANT_OWNER role (SPI saas.api.TenantOwnership) and saas.tenant.owner_identity_id.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.ownership_transfer (
  tenant_id            uuid        NOT NULL,
  id                   uuid        NOT NULL DEFAULT sys.uuid_v7(),
  path                 text        NOT NULL,
  status               text        NOT NULL,
  from_user_id         uuid,                                -- core.user_account (soft)
  from_identity_id     uuid,
  to_user_id           uuid        NOT NULL,                -- core.user_account (soft)
  to_identity_id       uuid        NOT NULL,
  reason               text        NOT NULL,
  evidence_ref         text,                                -- documents of legal authority (VENDOR_VERIFIED)
  requested_by_user    uuid,
  requested_by_operator uuid,
  decided_by_operator  uuid,
  decision_note        text,
  step_up_evidence     text,
  expires_at           timestamptz NOT NULL,
  created_at           timestamptz NOT NULL DEFAULT now(),
  decided_at           timestamptz,
  completed_at         timestamptz,
  CONSTRAINT ownership_transfer_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT ownership_transfer_path_ck CHECK (path IN ('OWNER_INITIATED', 'VENDOR_VERIFIED')),
  CONSTRAINT ownership_transfer_status_ck CHECK (status IN ('PENDING_ACCEPTANCE', 'PENDING_APPROVAL', 'COMPLETED',
                                                            'CANCELLED', 'REJECTED', 'EXPIRED')),
  CONSTRAINT ownership_transfer_evidence_ck CHECK (path <> 'VENDOR_VERIFIED' OR
                                                   (evidence_ref IS NOT NULL AND requested_by_operator IS NOT NULL)),
  CONSTRAINT ownership_transfer_four_eyes_ck CHECK (decided_by_operator IS NULL OR requested_by_operator IS NULL
                                                    OR decided_by_operator <> requested_by_operator)
);
CREATE UNIQUE INDEX ownership_transfer_open_uq ON saas.ownership_transfer (tenant_id)
  WHERE status IN ('PENDING_ACCEPTANCE', 'PENDING_APPROVAL');
COMMENT ON TABLE saas.ownership_transfer IS '[T] Tenant ownership transfers (BR-SAAS-020).';
COMMENT ON COLUMN saas.ownership_transfer.path IS 'pii:P0 OWNER_INITIATED | VENDOR_VERIFIED';
COMMENT ON COLUMN saas.ownership_transfer.status IS
  'pii:P0 PENDING_ACCEPTANCE | PENDING_APPROVAL | COMPLETED | CANCELLED | REJECTED | EXPIRED';
COMMENT ON COLUMN saas.ownership_transfer.from_user_id IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.from_identity_id IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.to_user_id IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.to_identity_id IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.reason IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.evidence_ref IS 'pii:P1 reference of the legal-authority documents (no file)';
COMMENT ON COLUMN saas.ownership_transfer.requested_by_user IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.requested_by_operator IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.decided_by_operator IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.decision_note IS 'pii:P1';
COMMENT ON COLUMN saas.ownership_transfer.step_up_evidence IS 'pii:P0 acr / auth_time of the owner and the new owner';
COMMENT ON COLUMN saas.ownership_transfer.expires_at IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.ownership_transfer');
CREATE POLICY platform_all ON saas.ownership_transfer FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT, UPDATE ON saas.ownership_transfer TO yhrm_platform;
GRANT SELECT ON saas.ownership_transfer TO yhrm_app_saas;
