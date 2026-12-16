-- saas: dashboards shared by Core role code (BR-SAAS-050; PM decision D-dev4-16 (c) of 2026-12-16). A viewer opens a
-- dashboard when they own it, hold one of audience_roles (role codes read through TenantUserDirectory, i.e. Core's
-- role assignments valid today) or hold one of audience_permissions (kept for groups that are not an assigned role,
-- e.g. direct managers, and for vendor templates). Widgets still run with the viewer's own scope and masking.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE saas.dashboard ADD COLUMN audience_roles text[] NOT NULL DEFAULT '{}';
COMMENT ON COLUMN saas.dashboard.audience_roles IS 'pii:P0';
