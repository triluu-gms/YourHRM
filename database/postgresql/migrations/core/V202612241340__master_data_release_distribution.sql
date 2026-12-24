-- core: master-data change distribution (BR-CORE-087, Dev4 core-p2).
--  1. core.master_data_release_change (global): what each release added, changed or retired, per dataset and item,
--     written by the platform release job in the release transaction (diff against the rows before the load).
--  2. core.master_data_release_notice (tenant): one notice per tenant and release, with the tenant's references to
--     values the release retired (locations / legal entities on a retired admin unit, payer bank accounts at a retired
--     bank, plus what other modules report through core.api.RetiredMasterDataReferences); acknowledged by an admin.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE core.master_data_release_change (
  release_no   bigint NOT NULL REFERENCES core.master_data_release (release_no),
  dataset      text   NOT NULL,                  -- COUNTRY, CURRENCY, ADMIN_UNIT, BANK, BANK_BRANCH, CODE_VALUE
  item_code    text   NOT NULL,                  -- code; BANK_BRANCH = bank/branch; CODE_VALUE = list/value
  change_type  text   NOT NULL,
  label        text,
  replaced_by  text,
  CONSTRAINT master_data_release_change_pk PRIMARY KEY (release_no, dataset, item_code),
  CONSTRAINT master_data_release_change_type_ck CHECK (change_type IN ('ADDED','CHANGED','RETIRED'))
);
COMMENT ON TABLE core.master_data_release_change IS
  '[P2] BR-CORE-087: items a master-data release added, changed or retired (global; written with the release).';
GRANT SELECT ON core.master_data_release_change TO yhrm_app_core;
GRANT SELECT, INSERT ON core.master_data_release_change TO yhrm_platform;

CREATE TABLE core.master_data_release_notice (
  tenant_id                uuid NOT NULL,
  id                       uuid NOT NULL DEFAULT sys.uuid_v7(),
  release_no               bigint NOT NULL,
  retired_reference_count  int    NOT NULL DEFAULT 0,
  retired_references       jsonb  NOT NULL DEFAULT '[]'::jsonb,   -- [{module, entity, recordId, label, dataset, code, replacedBy}]
  notified_at              timestamptz NOT NULL DEFAULT now(),
  acknowledged_at          timestamptz,
  acknowledged_by          uuid,
  CONSTRAINT master_data_release_notice_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT master_data_release_notice_uq UNIQUE (tenant_id, release_no),
  CONSTRAINT master_data_release_notice_ack_ck CHECK ((acknowledged_at IS NULL) = (acknowledged_by IS NULL)),
  CONSTRAINT master_data_release_notice_count_ck CHECK (retired_reference_count >= 0)
);
COMMENT ON TABLE core.master_data_release_notice IS
  '[P2] BR-CORE-087: a release announced to the tenant, with the tenant''s references to retired values.';
COMMENT ON COLUMN core.master_data_release_notice.retired_references IS
  'pii:P1 record labels (unit / location / account names), never account numbers';
CALL sys.enable_tenant_rls('core.master_data_release_notice');
GRANT SELECT, INSERT, UPDATE ON core.master_data_release_notice TO yhrm_app_core;
CALL audit.attach_row_audit('core.master_data_release_notice');
