-- saas: report designer and role dashboards (BR-SAAS-049/050; PM decision D-dev4-12 (b) of 2026-12-16). A design
-- names one governed dataset (a report of the catalogue, read through ReportProvider with the viewer's own data
-- scope and masking), its parameters and a closed-list spec (dimensions, measures, filters, chart type): never SQL.
-- A dashboard lays designs out as widgets and is shown to the holders of the audience permissions (role proxy until
-- Core exposes role membership to SaaS) and to its owner.
--
-- 1. saas.report_design [T]
-- 2. saas.dashboard [T]
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.report_design (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  name               text        NOT NULL,
  description        text,
  dataset_code       text        NOT NULL,                     -- report code of the catalogue
  parameters         jsonb       NOT NULL DEFAULT '{}'::jsonb,
  visualization      text        NOT NULL DEFAULT 'TABLE',
  spec               jsonb       NOT NULL,                     -- dimensions, measures, filters, sort, limit
  visibility         text        NOT NULL DEFAULT 'PRIVATE',
  owner_user_id      uuid        NOT NULL,                     -- core.user_account (soft)
  created_at         timestamptz NOT NULL DEFAULT now(),
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT report_design_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT report_design_name_ck CHECK (length(btrim(name)) BETWEEN 1 AND 120),
  CONSTRAINT report_design_dataset_ck CHECK (dataset_code ~ '^[a-z]+\.[a-z0-9_]+$'),
  CONSTRAINT report_design_visualization_ck CHECK (visualization IN ('TABLE','PIVOT','BAR','LINE','PIE')),
  CONSTRAINT report_design_visibility_ck CHECK (visibility IN ('PRIVATE','TENANT'))
);
CREATE INDEX report_design_owner_ix ON saas.report_design (tenant_id, owner_user_id);
COMMENT ON TABLE saas.report_design IS '[T] Designed reports on governed datasets (BR-SAAS-049).';
COMMENT ON COLUMN saas.report_design.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.id IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.name IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.description IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.dataset_code IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.parameters IS 'pii:P1 report parameters (ids of legal entities, units)';
COMMENT ON COLUMN saas.report_design.visualization IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.spec IS 'pii:P1 filters may hold values typed by the designer';
COMMENT ON COLUMN saas.report_design.visibility IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.owner_user_id IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.report_design.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.report_design.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.report_design');
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.report_design TO yhrm_app_saas;

CREATE TABLE saas.dashboard (
  tenant_id            uuid        NOT NULL,
  id                   uuid        NOT NULL DEFAULT sys.uuid_v7(),
  name                 text        NOT NULL,
  audience_permissions text[]      NOT NULL DEFAULT '{}',      -- shown to holders of any of them
  widgets              jsonb       NOT NULL DEFAULT '[]'::jsonb, -- [{designId, title, width}]
  owner_user_id        uuid        NOT NULL,                   -- core.user_account (soft)
  created_at           timestamptz NOT NULL DEFAULT now(),
  updated_at           timestamptz NOT NULL DEFAULT now(),
  version              int         NOT NULL DEFAULT 0,
  CONSTRAINT dashboard_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT dashboard_name_ck CHECK (length(btrim(name)) BETWEEN 1 AND 120)
);
COMMENT ON TABLE saas.dashboard IS '[T] Role dashboards made of designed reports (BR-SAAS-050).';
COMMENT ON COLUMN saas.dashboard.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.id IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.name IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.audience_permissions IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.widgets IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.owner_user_id IS 'pii:P1 user account id';
COMMENT ON COLUMN saas.dashboard.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.dashboard.version IS 'pii:P0';
CALL sys.enable_tenant_rls('saas.dashboard');
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.dashboard TO yhrm_app_saas;
