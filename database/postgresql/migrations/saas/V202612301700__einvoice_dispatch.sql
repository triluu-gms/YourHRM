-- saas: e-invoice issuing through a retried job and the invoice series per seller and year
-- (BR-SAAS-014/015, PM/BA D-dev1-10 [verify-legal]).
--   * saas.einvoice_series [P]: template number (mau so) and series (ky hieu, carries the year's last two digits) of
--     the vendor's legal entity (seller tax code) per calendar year, registered with the tax authority through the
--     provider; with_tax_authority_code = invoice with the tax authority's code (default, BA). The invoice number is
--     always the provider's, never generated here.
--   * invoice.einvoice_attempts / einvoice_next_attempt_at: approval sets einvoice_status PENDING; the provider is
--     called after the approval transaction, retried with back-off, FAILED ("dead") after the last attempt.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE saas.einvoice_series (
  id                       uuid        NOT NULL DEFAULT sys.uuid_v7(),
  seller_tax_code          text        NOT NULL,
  year                     int         NOT NULL,
  template_no              text        NOT NULL,
  series                   text        NOT NULL,
  with_tax_authority_code  boolean     NOT NULL DEFAULT true,
  provider                 text,
  is_active                boolean     NOT NULL DEFAULT true,
  created_at               timestamptz NOT NULL DEFAULT now(),
  created_by               uuid,
  CONSTRAINT einvoice_series_pk PRIMARY KEY (id),
  CONSTRAINT einvoice_series_year_ck CHECK (year BETWEEN 2020 AND 2100),
  CONSTRAINT einvoice_series_series_ck CHECK (series ~ '^[A-Z0-9]{4,8}$'),
  CONSTRAINT einvoice_series_template_ck CHECK (template_no ~ '^[0-9]{1,2}$')
);
CREATE UNIQUE INDEX einvoice_series_active_uq ON saas.einvoice_series (seller_tax_code, year) WHERE is_active;
COMMENT ON TABLE saas.einvoice_series IS '[P] E-invoice template/series of the vendor per seller and year (D-dev1-10).';
COMMENT ON COLUMN saas.einvoice_series.seller_tax_code IS 'pii:P0 MST of the vendor legal entity';
COMMENT ON COLUMN saas.einvoice_series.year IS 'pii:P0';
COMMENT ON COLUMN saas.einvoice_series.template_no IS 'pii:P0 mau so [verify-legal]';
COMMENT ON COLUMN saas.einvoice_series.series IS 'pii:P0 ky hieu, e.g. C26TYH [verify-legal]';
COMMENT ON COLUMN saas.einvoice_series.with_tax_authority_code IS 'pii:P0 invoice with the tax authority code';
COMMENT ON COLUMN saas.einvoice_series.provider IS 'pii:P0 provider adapter the series is registered with';
COMMENT ON COLUMN saas.einvoice_series.created_by IS 'pii:P1 platform operator id';
GRANT SELECT, INSERT, UPDATE ON saas.einvoice_series TO yhrm_platform;

ALTER TABLE saas.invoice ADD COLUMN einvoice_attempts int NOT NULL DEFAULT 0;
ALTER TABLE saas.invoice ADD COLUMN einvoice_next_attempt_at timestamptz;
COMMENT ON COLUMN saas.invoice.einvoice_attempts IS 'pii:P0 provider calls made for the pending issue';
COMMENT ON COLUMN saas.invoice.einvoice_next_attempt_at IS 'pii:P0 when the dispatcher calls the provider again';
CREATE INDEX invoice_einvoice_pending_ix ON saas.invoice (einvoice_next_attempt_at) WHERE einvoice_status = 'PENDING';
