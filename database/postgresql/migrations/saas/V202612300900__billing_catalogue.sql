-- saas: commercial catalogue, Phase 2 (BR-SAAS-006 plans/editions with versions, BR-SAAS-010 price book, volume tiers,
-- minimum monthly fee, prepay discounts, promotion codes; contract price overrides stay on saas.subscription_item).
--   * saas.plan_version: lifecycle DRAFT -> PUBLISHED -> RETIRED, support level, immutable once published (trigger).
--     Rows that exist already are PUBLISHED (P1 plans keep working unchanged).
--   * saas.price_book / price_book_entry / price_tier  [P]: list prices in VND excluding VAT, per module / add-on, per
--     plan or for every plan; pricing model PEPM (flat unit), PEPM_VOLUME (whole quantity at the tier's price),
--     PEPM_GRADUATED (each tier priced on its own) or FLAT (per month).
--   * saas.promo_code [P] and saas.promo_redemption [T].
--   * saas.subscription.price_book_id: the book a subscription is priced from (NULL = the default book).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

-- ---------------------------------------------------------------------------------------------------------------
-- Plan versions: lifecycle and immutability
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE saas.plan_version ADD COLUMN status text NOT NULL DEFAULT 'PUBLISHED';
ALTER TABLE saas.plan_version ADD COLUMN support_level text;
ALTER TABLE saas.plan_version ADD COLUMN notes text;
ALTER TABLE saas.plan_version ADD COLUMN created_by uuid;
ALTER TABLE saas.plan_version ADD COLUMN published_at timestamptz;
ALTER TABLE saas.plan_version ADD COLUMN published_by uuid;
ALTER TABLE saas.plan_version ADD CONSTRAINT plan_version_status_ck
  CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED'));
ALTER TABLE saas.plan_version ADD CONSTRAINT plan_version_support_ck
  CHECK (support_level IS NULL OR support_level IN ('STANDARD', 'PRIORITY', 'PREMIUM'));
ALTER TABLE saas.plan_version ADD CONSTRAINT plan_version_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from);
COMMENT ON COLUMN saas.plan_version.status IS 'pii:P0 DRAFT (editable) | PUBLISHED (on sale, immutable) | RETIRED';
COMMENT ON COLUMN saas.plan_version.support_level IS 'pii:P0 STANDARD | PRIORITY | PREMIUM (BR-SAAS-006)';
COMMENT ON COLUMN saas.plan_version.notes IS 'pii:P0 release note of the version';
COMMENT ON COLUMN saas.plan_version.created_by IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.plan_version.published_at IS 'pii:P0';
COMMENT ON COLUMN saas.plan_version.published_by IS 'pii:P1 platform operator id';

ALTER TABLE saas.plan ADD COLUMN description text;
COMMENT ON COLUMN saas.plan.description IS 'pii:P0 marketing description of the edition';

-- A published version keeps its content: only the end of sale (valid_to) and RETIRED may change.
CREATE OR REPLACE FUNCTION saas.tg_plan_version_immutable()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' THEN
      RAISE EXCEPTION 'plan version % is % and cannot be deleted', OLD.id, OLD.status USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (NEW.modules IS DISTINCT FROM OLD.modules OR NEW.features IS DISTINCT FROM OLD.features
      OR NEW.limits IS DISTINCT FROM OLD.limits OR NEW.support_level IS DISTINCT FROM OLD.support_level
      OR NEW.valid_from IS DISTINCT FROM OLD.valid_from OR NEW.plan_id IS DISTINCT FROM OLD.plan_id
      OR NEW.plan_version IS DISTINCT FROM OLD.plan_version
      OR (OLD.status = 'RETIRED' AND NEW.status <> 'RETIRED')
      OR (OLD.status = 'PUBLISHED' AND NEW.status = 'DRAFT')) THEN
    RAISE EXCEPTION 'plan version % is % and immutable', OLD.id, OLD.status USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_plan_version_immutable BEFORE UPDATE OR DELETE ON saas.plan_version
  FOR EACH ROW EXECUTE FUNCTION saas.tg_plan_version_immutable();

GRANT DELETE ON saas.plan_version TO yhrm_platform;   -- drafts only (trigger)

-- ---------------------------------------------------------------------------------------------------------------
-- Price book  [P]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.price_book (
  id                       uuid        NOT NULL DEFAULT sys.uuid_v7(),
  code                     text        NOT NULL,
  name                     text        NOT NULL,
  currency_code            sys.currency_code NOT NULL DEFAULT 'VND',
  vat_category             text        NOT NULL DEFAULT 'RATE',
  vat_rate                 sys.rate    NOT NULL DEFAULT 0,
  quarterly_discount_rate  sys.rate    NOT NULL DEFAULT 0,
  annual_discount_rate     sys.rate    NOT NULL DEFAULT 0,
  is_default               boolean     NOT NULL DEFAULT false,
  status                   text        NOT NULL DEFAULT 'DRAFT',
  valid_from               date        NOT NULL,
  valid_to                 date,
  created_at               timestamptz NOT NULL DEFAULT now(),
  created_by               uuid,
  published_at             timestamptz,
  published_by             uuid,
  CONSTRAINT price_book_pk PRIMARY KEY (id),
  CONSTRAINT price_book_code_uq UNIQUE (code),
  CONSTRAINT price_book_status_ck CHECK (status IN ('DRAFT', 'PUBLISHED', 'RETIRED')),
  CONSTRAINT price_book_vat_ck CHECK (vat_category IN ('RATE', 'EXEMPT', 'NOT_DECLARED')
                                      AND vat_rate >= 0 AND vat_rate < 1
                                      AND (vat_category = 'RATE' OR vat_rate = 0)),
  CONSTRAINT price_book_discount_ck CHECK (quarterly_discount_rate >= 0 AND quarterly_discount_rate < 1
                                           AND annual_discount_rate >= 0 AND annual_discount_rate < 1),
  CONSTRAINT price_book_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from)
);
COMMENT ON TABLE saas.price_book IS
  '[P] List prices in VND excluding VAT (BR-SAAS-010). One default PUBLISHED book prices subscriptions without '
  'their own book; prepay discounts by billing cycle; VAT category/rate of the vendor''s invoice [verify-legal].';
COMMENT ON COLUMN saas.price_book.code IS 'pii:P0';
COMMENT ON COLUMN saas.price_book.name IS 'pii:P0';
COMMENT ON COLUMN saas.price_book.currency_code IS 'pii:P0 VND';
COMMENT ON COLUMN saas.price_book.vat_category IS
  'pii:P0 RATE (vat_rate applies) | EXEMPT (khong chiu thue, e.g. software services) | NOT_DECLARED [verify-legal]';
COMMENT ON COLUMN saas.price_book.vat_rate IS 'pii:P0 VAT rate of the invoice lines, 0..1 [verify-legal]';
COMMENT ON COLUMN saas.price_book.quarterly_discount_rate IS 'pii:P0 discount when billed (prepaid) quarterly';
COMMENT ON COLUMN saas.price_book.annual_discount_rate IS 'pii:P0 discount when billed (prepaid) annually';
COMMENT ON COLUMN saas.price_book.is_default IS 'pii:P0 the book of subscriptions without their own';
COMMENT ON COLUMN saas.price_book.status IS 'pii:P0 DRAFT | PUBLISHED (immutable) | RETIRED';
COMMENT ON COLUMN saas.price_book.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.price_book.valid_to IS 'pii:P0 exclusive';
COMMENT ON COLUMN saas.price_book.created_by IS 'pii:P1 platform operator id';
COMMENT ON COLUMN saas.price_book.published_at IS 'pii:P0';
COMMENT ON COLUMN saas.price_book.published_by IS 'pii:P1 platform operator id';
-- at most one default published book for any day
ALTER TABLE saas.price_book ADD CONSTRAINT price_book_default_ex EXCLUDE USING gist (
  currency_code WITH =, daterange(valid_from, valid_to, '[)') WITH &&)
  WHERE (is_default AND status = 'PUBLISHED');

CREATE TABLE saas.price_book_entry (
  id                       uuid        NOT NULL DEFAULT sys.uuid_v7(),
  price_book_id            uuid        NOT NULL REFERENCES saas.price_book (id),
  item_code                text        NOT NULL,             -- core | hr | att | pay | rec | addon.<name>
  plan_code                text,                             -- NULL = every plan
  pricing_model            text        NOT NULL DEFAULT 'PEPM',
  unit_price_amount        sys.money_amount NOT NULL DEFAULT 0,
  minimum_monthly_amount   sys.money_amount NOT NULL DEFAULT 0,
  created_at               timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT price_book_entry_pk PRIMARY KEY (id),
  CONSTRAINT price_book_entry_model_ck CHECK (pricing_model IN ('PEPM', 'PEPM_VOLUME', 'PEPM_GRADUATED', 'FLAT')),
  CONSTRAINT price_book_entry_amount_ck CHECK (unit_price_amount >= 0 AND minimum_monthly_amount >= 0)
);
CREATE UNIQUE INDEX price_book_entry_uq ON saas.price_book_entry (price_book_id, item_code, coalesce(plan_code, ''));
COMMENT ON TABLE saas.price_book_entry IS '[P] List price of one module / add-on in a price book (BR-SAAS-010).';
COMMENT ON COLUMN saas.price_book_entry.item_code IS 'pii:P0 module code or addon.<name>';
COMMENT ON COLUMN saas.price_book_entry.plan_code IS 'pii:P0 plan the price is for; NULL = every plan';
COMMENT ON COLUMN saas.price_book_entry.pricing_model IS 'pii:P0 PEPM | PEPM_VOLUME | PEPM_GRADUATED | FLAT';
COMMENT ON COLUMN saas.price_book_entry.unit_price_amount IS 'pii:P0 VND excl. VAT per employee-month (PEPM) or per month (FLAT)';
COMMENT ON COLUMN saas.price_book_entry.minimum_monthly_amount IS 'pii:P0 minimum monthly fee of the item, VND excl. VAT';

CREATE TABLE saas.price_tier (
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  entry_id           uuid        NOT NULL REFERENCES saas.price_book_entry (id) ON DELETE CASCADE,
  from_quantity      int         NOT NULL,                   -- inclusive, first tier starts at 1
  to_quantity        int,                                    -- inclusive; NULL = no upper bound
  unit_price_amount  sys.money_amount NOT NULL,
  CONSTRAINT price_tier_pk PRIMARY KEY (id),
  CONSTRAINT price_tier_uq UNIQUE (entry_id, from_quantity),
  CONSTRAINT price_tier_range_ck CHECK (from_quantity >= 1 AND (to_quantity IS NULL OR to_quantity >= from_quantity)
                                        AND unit_price_amount >= 0)
);
COMMENT ON TABLE saas.price_tier IS '[P] Volume tiers of a PEPM_VOLUME / PEPM_GRADUATED entry (BR-SAAS-010).';
COMMENT ON COLUMN saas.price_tier.from_quantity IS 'pii:P0';
COMMENT ON COLUMN saas.price_tier.to_quantity IS 'pii:P0';
COMMENT ON COLUMN saas.price_tier.unit_price_amount IS 'pii:P0 VND excl. VAT per employee-month';

-- A published book keeps its prices.
CREATE OR REPLACE FUNCTION saas.tg_price_book_immutable()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  b uuid;
  s text;
BEGIN
  IF TG_TABLE_NAME = 'price_book' THEN
    IF TG_OP = 'DELETE' THEN
      IF OLD.status <> 'DRAFT' THEN
        RAISE EXCEPTION 'price book % is %', OLD.code, OLD.status USING ERRCODE = '55000';
      END IF;
      RETURN OLD;
    END IF;
    IF OLD.status <> 'DRAFT' AND (NEW.vat_category IS DISTINCT FROM OLD.vat_category
        OR NEW.vat_rate IS DISTINCT FROM OLD.vat_rate OR NEW.currency_code IS DISTINCT FROM OLD.currency_code
        OR NEW.quarterly_discount_rate IS DISTINCT FROM OLD.quarterly_discount_rate
        OR NEW.annual_discount_rate IS DISTINCT FROM OLD.annual_discount_rate
        OR NEW.valid_from IS DISTINCT FROM OLD.valid_from OR NEW.is_default IS DISTINCT FROM OLD.is_default
        OR NEW.code IS DISTINCT FROM OLD.code
        OR (OLD.status = 'RETIRED' AND NEW.status <> 'RETIRED')
        OR (OLD.status = 'PUBLISHED' AND NEW.status = 'DRAFT')) THEN
      RAISE EXCEPTION 'price book % is % and immutable', OLD.code, OLD.status USING ERRCODE = '55000';
    END IF;
    RETURN NEW;
  END IF;
  IF TG_TABLE_NAME = 'price_book_entry' THEN
    b := CASE WHEN TG_OP = 'INSERT' THEN NEW.price_book_id ELSE OLD.price_book_id END;
  ELSE
    SELECT e.price_book_id INTO b FROM saas.price_book_entry e
     WHERE e.id = CASE WHEN TG_OP = 'INSERT' THEN NEW.entry_id ELSE OLD.entry_id END;
  END IF;
  SELECT status INTO s FROM saas.price_book WHERE id = b;
  IF s IS NOT NULL AND s <> 'DRAFT' THEN
    RAISE EXCEPTION 'price book % is % and immutable', b, s USING ERRCODE = '55000';
  END IF;
  RETURN coalesce(NEW, OLD);
END $$;
CREATE TRIGGER trg_price_book_immutable BEFORE UPDATE OR DELETE ON saas.price_book
  FOR EACH ROW EXECUTE FUNCTION saas.tg_price_book_immutable();
CREATE TRIGGER trg_price_book_immutable BEFORE INSERT OR UPDATE OR DELETE ON saas.price_book_entry
  FOR EACH ROW EXECUTE FUNCTION saas.tg_price_book_immutable();
CREATE TRIGGER trg_price_book_immutable BEFORE INSERT OR UPDATE OR DELETE ON saas.price_tier
  FOR EACH ROW EXECUTE FUNCTION saas.tg_price_book_immutable();

-- ---------------------------------------------------------------------------------------------------------------
-- Promotion codes  [P] and their redemptions  [T]
-- ---------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.promo_code (
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  code               text        NOT NULL,
  description        text        NOT NULL,
  discount_type      text        NOT NULL,                   -- PERCENT | AMOUNT
  discount_value     numeric(19,4) NOT NULL,                 -- 0..1 for PERCENT, VND per month for AMOUNT
  applies_to         text[],                                 -- item codes; NULL = the whole subscription
  duration_months    int,                                    -- NULL = for the life of the subscription
  max_redemptions    int,
  valid_from         date        NOT NULL,
  valid_to           date,                                   -- exclusive: last day it can be redeemed + 1
  is_active          boolean     NOT NULL DEFAULT true,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT promo_code_pk PRIMARY KEY (id),
  CONSTRAINT promo_code_uq UNIQUE (code),
  CONSTRAINT promo_code_format_ck CHECK (code ~ '^[A-Z0-9][A-Z0-9_-]{2,31}$'),
  CONSTRAINT promo_code_type_ck CHECK ((discount_type = 'PERCENT' AND discount_value > 0 AND discount_value <= 1)
                                       OR (discount_type = 'AMOUNT' AND discount_value > 0)),
  CONSTRAINT promo_code_limits_ck CHECK ((duration_months IS NULL OR duration_months > 0)
                                         AND (max_redemptions IS NULL OR max_redemptions > 0)),
  CONSTRAINT promo_code_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from)
);
COMMENT ON TABLE saas.promo_code IS '[P] Promotion codes (BR-SAAS-010).';
COMMENT ON COLUMN saas.promo_code.code IS 'pii:P0';
COMMENT ON COLUMN saas.promo_code.description IS 'pii:P0';
COMMENT ON COLUMN saas.promo_code.discount_type IS 'pii:P0 PERCENT | AMOUNT';
COMMENT ON COLUMN saas.promo_code.discount_value IS 'pii:P0 fraction for PERCENT, VND per month for AMOUNT';
COMMENT ON COLUMN saas.promo_code.applies_to IS 'pii:P0 item codes discounted; NULL = every item';
COMMENT ON COLUMN saas.promo_code.duration_months IS 'pii:P0 months the discount lasts from redemption';
COMMENT ON COLUMN saas.promo_code.max_redemptions IS 'pii:P0';
COMMENT ON COLUMN saas.promo_code.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.promo_code.valid_to IS 'pii:P0 exclusive';
COMMENT ON COLUMN saas.promo_code.is_active IS 'pii:P0';
COMMENT ON COLUMN saas.promo_code.created_by IS 'pii:P1 platform operator id';

CREATE TABLE saas.promo_redemption (
  tenant_id          uuid        NOT NULL,
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  promo_code_id      uuid        NOT NULL REFERENCES saas.promo_code (id),
  subscription_id    uuid        NOT NULL,
  valid_from         date        NOT NULL,
  valid_to           date,                                   -- exclusive; NULL = as long as the subscription
  redeemed_at        timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  CONSTRAINT promo_redemption_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT promo_redemption_uq UNIQUE (tenant_id, promo_code_id),
  CONSTRAINT promo_redemption_subscription_fk FOREIGN KEY (tenant_id, subscription_id)
    REFERENCES saas.subscription (tenant_id, id)
);
COMMENT ON TABLE saas.promo_redemption IS '[T] A promotion code applied to a subscription (once per tenant).';
COMMENT ON COLUMN saas.promo_redemption.promo_code_id IS 'pii:P0';
COMMENT ON COLUMN saas.promo_redemption.subscription_id IS 'pii:P0';
COMMENT ON COLUMN saas.promo_redemption.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.promo_redemption.valid_to IS 'pii:P0 exclusive';
COMMENT ON COLUMN saas.promo_redemption.redeemed_at IS 'pii:P0';
COMMENT ON COLUMN saas.promo_redemption.created_by IS 'pii:P1 operator or tenant user id';
CALL sys.enable_tenant_rls('saas.promo_redemption');
CREATE POLICY platform_all ON saas.promo_redemption FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);

-- ---------------------------------------------------------------------------------------------------------------
-- Subscription: its price book
-- ---------------------------------------------------------------------------------------------------------------
ALTER TABLE saas.subscription ADD COLUMN price_book_id uuid REFERENCES saas.price_book (id);
COMMENT ON COLUMN saas.subscription.price_book_id IS 'pii:P0 price book of the subscription; NULL = the default book';

GRANT SELECT, INSERT, UPDATE, DELETE ON saas.price_book, saas.price_book_entry, saas.price_tier TO yhrm_platform;
GRANT SELECT, INSERT, UPDATE ON saas.promo_code, saas.promo_redemption TO yhrm_platform;
GRANT SELECT ON saas.price_book, saas.price_book_entry, saas.price_tier, saas.promo_code TO yhrm_app_saas;
GRANT SELECT, INSERT ON saas.promo_redemption TO yhrm_app_saas;
