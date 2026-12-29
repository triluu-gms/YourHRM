-- saas: white-label (BR-SAAS-029) and custom domain (BR-SAAS-030), add-ons addon.white_label / addon.custom_domain.
--   * tenant_branding [T]     : product name, primary colour and logo (bytes kept here, <= 256 KiB, PNG/JPEG/WebP only:
--                               no SVG, which can carry script) shown in the web shell, the sign-in page of the tenant's
--                               host and the system e-mail.
--   * mail_sender_domain [T]  : the tenant's own sender domain for system e-mail. Used as From only once the DNS checks
--                               pass: ownership TXT, SPF including the platform relay, DKIM selector delegated to the
--                               platform key. The relay keeps signing; no private key is stored here.
--   * tenant_domain [T]       : the tenant's custom host name (hr.customer.vn). Verified by an ownership TXT record and a
--                               CNAME to the platform edge; the edge then obtains the TLS certificate itself (on-demand
--                               ACME, it asks /api/v1/public/edge/domain-check before issuing), the platform probes the
--                               served certificate. The default host <slug>.<base domain> needs no row.
-- The platform pool reads the three tables before any tenant is bound (host name -> tenant on the sign-in page, the
-- edge's question, the nightly re-check) and updates only the check columns of the domain tables.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ------------------------------------------------------------------------------------------------ branding
CREATE TABLE saas.tenant_branding (
  tenant_id        uuid        NOT NULL,
  id               uuid        NOT NULL DEFAULT sys.uuid_v7(),
  product_name     text,
  primary_color    text,
  logo             bytea,
  logo_media_type  text,
  logo_sha256      text,
  version          integer     NOT NULL DEFAULT 1,
  updated_at       timestamptz NOT NULL DEFAULT now(),
  updated_by       uuid,
  CONSTRAINT tenant_branding_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_branding_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT tenant_branding_name_ck CHECK (product_name IS NULL
      OR (length(btrim(product_name)) BETWEEN 1 AND 60 AND product_name !~ '[<>"\r\n]')),
  CONSTRAINT tenant_branding_color_ck CHECK (primary_color IS NULL OR primary_color ~ '^#[0-9a-f]{6}$'),
  CONSTRAINT tenant_branding_logo_ck CHECK ((logo IS NULL) = (logo_media_type IS NULL)
      AND (logo IS NULL) = (logo_sha256 IS NULL)
      AND (logo IS NULL OR octet_length(logo) <= 262144)
      AND (logo_media_type IS NULL OR logo_media_type IN ('image/png','image/jpeg','image/webp')))
);
COMMENT ON TABLE saas.tenant_branding IS '[T] White-label branding of the tenant (BR-SAAS-029).';
COMMENT ON COLUMN saas.tenant_branding.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_branding.id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_branding.product_name IS 'pii:P0 product name shown instead of YourHRM';
COMMENT ON COLUMN saas.tenant_branding.primary_color IS 'pii:P0 #rrggbb';
COMMENT ON COLUMN saas.tenant_branding.logo IS 'pii:P0 company logo image';
COMMENT ON COLUMN saas.tenant_branding.logo_media_type IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_branding.logo_sha256 IS 'pii:P0 cache key of the logo';
COMMENT ON COLUMN saas.tenant_branding.version IS 'pii:P0 bumped on each change';
COMMENT ON COLUMN saas.tenant_branding.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_branding.updated_by IS 'pii:P1 core.user_account (soft)';
CALL sys.enable_tenant_rls('saas.tenant_branding'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.tenant_branding TO yhrm_app_saas;

-- ------------------------------------------------------------------------------------------------ sender domain
CREATE TABLE saas.mail_sender_domain (
  tenant_id           uuid        NOT NULL,
  id                  uuid        NOT NULL DEFAULT sys.uuid_v7(),
  domain              text        NOT NULL,
  local_part          text        NOT NULL DEFAULT 'no-reply',
  verification_token  text        NOT NULL,
  dkim_selector       text        NOT NULL,
  status              text        NOT NULL DEFAULT 'PENDING',
  ownership_ok        boolean     NOT NULL DEFAULT false,
  spf_ok              boolean     NOT NULL DEFAULT false,
  dkim_ok             boolean     NOT NULL DEFAULT false,
  last_checked_at     timestamptz,
  last_error          text,
  verified_at         timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  created_by          uuid,
  CONSTRAINT mail_sender_domain_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT mail_sender_domain_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT mail_sender_domain_name_ck CHECK (domain ~ '^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$'
      AND length(domain) <= 253),
  CONSTRAINT mail_sender_domain_local_ck CHECK (local_part ~ '^[a-z0-9]([a-z0-9._-]{0,62}[a-z0-9])?$'),
  CONSTRAINT mail_sender_domain_selector_ck CHECK (dkim_selector ~ '^[a-z0-9-]{1,63}$'),
  CONSTRAINT mail_sender_domain_status_ck CHECK (status IN ('PENDING','VERIFIED','FAILED')),
  CONSTRAINT mail_sender_domain_verified_ck CHECK (status <> 'VERIFIED' OR (ownership_ok AND spf_ok AND dkim_ok)),
  CONSTRAINT mail_sender_domain_error_ck CHECK (last_error IS NULL OR length(last_error) <= 500)
);
CREATE UNIQUE INDEX mail_sender_domain_domain_uq ON saas.mail_sender_domain (domain);
COMMENT ON TABLE saas.mail_sender_domain IS '[T] Own sender domain of the tenant''s system e-mail, SPF/DKIM checked (BR-SAAS-029).';
COMMENT ON COLUMN saas.mail_sender_domain.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.id IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.domain IS 'pii:P0 company domain';
COMMENT ON COLUMN saas.mail_sender_domain.local_part IS 'pii:P0 mailbox name of the From address (no-reply)';
COMMENT ON COLUMN saas.mail_sender_domain.verification_token IS 'pii:P0 value of the ownership TXT record';
COMMENT ON COLUMN saas.mail_sender_domain.dkim_selector IS 'pii:P0 DKIM selector delegated to the platform key';
COMMENT ON COLUMN saas.mail_sender_domain.status IS 'pii:P0 PENDING | VERIFIED | FAILED';
COMMENT ON COLUMN saas.mail_sender_domain.ownership_ok IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.spf_ok IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.dkim_ok IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.last_checked_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.last_error IS 'pii:P0 which DNS record is missing';
COMMENT ON COLUMN saas.mail_sender_domain.verified_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.mail_sender_domain.created_by IS 'pii:P1 core.user_account (soft)';
CALL sys.enable_tenant_rls('saas.mail_sender_domain'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.mail_sender_domain TO yhrm_app_saas;

-- ------------------------------------------------------------------------------------------------ custom domain
CREATE TABLE saas.tenant_domain (
  tenant_id           uuid        NOT NULL,
  id                  uuid        NOT NULL DEFAULT sys.uuid_v7(),
  hostname            text        NOT NULL,
  verification_token  text        NOT NULL,
  status              text        NOT NULL DEFAULT 'PENDING',
  cert_status         text        NOT NULL DEFAULT 'NONE',
  cert_expires_at     timestamptz,
  last_checked_at     timestamptz,
  last_error          text,
  verified_at         timestamptz,
  activated_at        timestamptz,
  created_at          timestamptz NOT NULL DEFAULT now(),
  created_by          uuid,
  CONSTRAINT tenant_domain_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT tenant_domain_tenant_uq UNIQUE (tenant_id),
  CONSTRAINT tenant_domain_host_ck CHECK (hostname ~ '^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$'
      AND length(hostname) <= 253),
  CONSTRAINT tenant_domain_status_ck CHECK (status IN ('PENDING','VERIFIED','ACTIVE','FAILED')),
  CONSTRAINT tenant_domain_cert_ck CHECK (cert_status IN ('NONE','PENDING','ISSUED','EXPIRING','FAILED')),
  CONSTRAINT tenant_domain_active_ck CHECK (status <> 'ACTIVE' OR cert_status IN ('ISSUED','EXPIRING')),
  CONSTRAINT tenant_domain_error_ck CHECK (last_error IS NULL OR length(last_error) <= 500)
);
CREATE UNIQUE INDEX tenant_domain_hostname_uq ON saas.tenant_domain (hostname);
COMMENT ON TABLE saas.tenant_domain IS '[T] Custom host name of the tenant with a platform-managed TLS certificate (BR-SAAS-030).';
COMMENT ON COLUMN saas.tenant_domain.tenant_id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.id IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.hostname IS 'pii:P0 e.g. hr.customer.vn';
COMMENT ON COLUMN saas.tenant_domain.verification_token IS 'pii:P0 value of the ownership TXT record';
COMMENT ON COLUMN saas.tenant_domain.status IS 'pii:P0 PENDING | VERIFIED (edge may issue) | ACTIVE (certificate served) | FAILED';
COMMENT ON COLUMN saas.tenant_domain.cert_status IS 'pii:P0 NONE | PENDING | ISSUED | EXPIRING | FAILED';
COMMENT ON COLUMN saas.tenant_domain.cert_expires_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.last_checked_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.last_error IS 'pii:P0 which check failed';
COMMENT ON COLUMN saas.tenant_domain.verified_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.activated_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.tenant_domain.created_by IS 'pii:P1 core.user_account (soft)';
CALL sys.enable_tenant_rls('saas.tenant_domain'::regclass);
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.tenant_domain TO yhrm_app_saas;

-- ------------------------------------------------------------------------------------------------ platform reads
CREATE POLICY platform_read ON saas.tenant_domain FOR SELECT TO yhrm_platform USING (true);
CREATE POLICY platform_check ON saas.tenant_domain FOR UPDATE TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT ON saas.tenant_domain TO yhrm_platform;
GRANT UPDATE (status, cert_status, cert_expires_at, last_checked_at, last_error, verified_at, activated_at)
  ON saas.tenant_domain TO yhrm_platform;

CREATE POLICY platform_read ON saas.mail_sender_domain FOR SELECT TO yhrm_platform USING (true);
CREATE POLICY platform_check ON saas.mail_sender_domain FOR UPDATE TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT ON saas.mail_sender_domain TO yhrm_platform;
GRANT UPDATE (status, ownership_ok, spf_ok, dkim_ok, last_checked_at, last_error, verified_at)
  ON saas.mail_sender_domain TO yhrm_platform;
