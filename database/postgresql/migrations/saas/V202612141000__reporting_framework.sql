-- saas: reporting framework, statutory templates and the output file centre (EP-SAAS-07; BR-SAAS-046, 052, 059, 060,
-- 062; US-SAAS-046..052). The report catalogue itself is code: modules register their reports through the
-- vn.yourhrm.saas.api.ReportProvider SPI at start-up, so it needs no table.
--
-- 1. saas.statutory_template [G]: versioned templates of state forms (form code, version, validity, output format,
--    field mapping, XSD), authored and published by the platform legal team with the four-eyes flow of the legal
--    packs (P10), independent of application releases. One PUBLISHED version per form and date (exclusion); the
--    version in force is chosen by the reporting period. Content is immutable once approved; a published version can
--    only be closed (valid_to) when a later one is published, superseded or withdrawn.
-- 2. saas.output_file_event [T]: the history of the output file centre: every download (with the checksum of the
--    bytes served and the step-up evidence) and every "uploaded to bank / eTax / accounting" mark. The files stay
--    with their owner module (Payroll); this table holds soft references only. Append-only.
SET lock_timeout = '3s';

-- ---------------------------------------------------------------------------------------------- statutory templates
CREATE TABLE saas.statutory_template (
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  form_code         text NOT NULL,                       -- e.g. 05_KK, 05_QTT, D02_LT, LABOUR_CHANGE_6M
  template_version  text NOT NULL,                       -- the state form version, e.g. "TT80-2021"
  owner_module      text NOT NULL,                       -- module that fills it: hr | att | pay
  title_vi          text NOT NULL,
  title_en          text NOT NULL,
  output_format     text NOT NULL,                       -- XML | XLSX | PDF | CSV (official format of the portal)
  valid_from        date NOT NULL,
  valid_to          date,                                -- exclusive
  valid_during      daterange GENERATED ALWAYS AS (daterange(valid_from, valid_to, '[)')) STORED,
  field_mapping     jsonb NOT NULL DEFAULT '[]'::jsonb,  -- [{key,labelVi,labelEn,section,type,required,maxLength,pattern,target}]
  xsd_text          text,                                -- official XSD (XML forms); never fetched from the network
  legal_references  jsonb NOT NULL DEFAULT '[]'::jsonb,  -- [{"doc":"80/2021/TT-BTC","article":"Phụ lục II"}]
  status            text NOT NULL DEFAULT 'DRAFT',
  content_sha256    text,                                -- hash of format + mapping + XSD at publication
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,                                -- operator
  approved_at       timestamptz,
  approved_by       uuid,                                -- operator other than the author (four eyes)
  published_at      timestamptz,
  published_by      uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT statutory_template_pk PRIMARY KEY (id),
  CONSTRAINT statutory_template_version_uq UNIQUE (form_code, template_version),
  CONSTRAINT statutory_template_code_ck CHECK (form_code ~ '^[A-Z0-9][A-Z0-9_]*$'),
  CONSTRAINT statutory_template_module_ck CHECK (owner_module IN ('core','hr','att','pay','rec')),
  CONSTRAINT statutory_template_format_ck CHECK (output_format IN ('XML','XLSX','PDF','CSV')),
  CONSTRAINT statutory_template_status_ck CHECK (status IN ('DRAFT','APPROVED','PUBLISHED','SUPERSEDED','WITHDRAWN')),
  CONSTRAINT statutory_template_period_ck CHECK (valid_to IS NULL OR valid_to > valid_from),
  CONSTRAINT statutory_template_mapping_ck CHECK (jsonb_typeof(field_mapping) = 'array'),
  CONSTRAINT statutory_template_xsd_ck CHECK (output_format <> 'XML' OR status = 'DRAFT' OR xsd_text IS NOT NULL),
  CONSTRAINT statutory_template_approved_ck CHECK (status = 'DRAFT' OR (approved_by IS NOT NULL AND approved_at IS NOT NULL)),
  CONSTRAINT statutory_template_published_ck CHECK (status IN ('DRAFT','APPROVED') OR
                                                    (published_at IS NOT NULL AND content_sha256 IS NOT NULL)),
  CONSTRAINT statutory_template_four_eyes_ck CHECK (approved_by IS NULL OR created_by IS NULL OR approved_by <> created_by),
  CONSTRAINT statutory_template_in_force_ex EXCLUDE USING gist (form_code WITH =, valid_during WITH &&)
    WHERE (status = 'PUBLISHED')
);
CREATE INDEX statutory_template_form_ix ON saas.statutory_template (form_code, valid_from);
COMMENT ON TABLE saas.statutory_template IS
  '[G] Versioned statutory form templates (BR-SAAS-052): layout mapping + XSD, published without a release.';
COMMENT ON COLUMN saas.statutory_template.form_code IS 'pii:P0';
COMMENT ON COLUMN saas.statutory_template.template_version IS 'pii:P0';
COMMENT ON COLUMN saas.statutory_template.field_mapping IS 'pii:P0 field definitions only, never data';
COMMENT ON COLUMN saas.statutory_template.xsd_text IS 'pii:P0';
COMMENT ON COLUMN saas.statutory_template.created_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.statutory_template.approved_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.statutory_template.published_by IS 'pii:P1 operator id';

-- Content is immutable once approved. Allowed afterwards: APPROVED -> DRAFT (sign-off void) | PUBLISHED;
-- PUBLISHED -> SUPERSEDED | WITHDRAWN, or closing valid_to (an earlier, non-null end) while staying PUBLISHED;
-- SUPERSEDED -> WITHDRAWN. Only a DRAFT may be deleted.
CREATE OR REPLACE FUNCTION saas.tg_statutory_template_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  v_mutable text[] := ARRAY['status','approved_at','approved_by','published_at','published_by','content_sha256',
                            'valid_to','valid_during','updated_at','version'];
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' THEN
      RAISE EXCEPTION 'statutory template % is % and cannot be deleted', OLD.id, OLD.status USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status = 'DRAFT' THEN
    RETURN NEW;
  END IF;
  IF (to_jsonb(NEW) - v_mutable) IS DISTINCT FROM (to_jsonb(OLD) - v_mutable) THEN
    RAISE EXCEPTION 'statutory template % is % and its content is immutable', OLD.id, OLD.status
      USING ERRCODE = '55000';
  END IF;
  IF NOT (
       (OLD.status = 'APPROVED' AND NEW.status IN ('DRAFT','APPROVED','PUBLISHED'))
    OR (OLD.status = 'PUBLISHED' AND NEW.status IN ('PUBLISHED','SUPERSEDED','WITHDRAWN'))
    OR (OLD.status = 'SUPERSEDED' AND NEW.status IN ('SUPERSEDED','WITHDRAWN'))
    OR (OLD.status = 'WITHDRAWN' AND NEW.status = 'WITHDRAWN')) THEN
    RAISE EXCEPTION 'statutory template % cannot move from % to %', OLD.id, OLD.status, NEW.status
      USING ERRCODE = '55000';
  END IF;
  IF OLD.status IN ('PUBLISHED','SUPERSEDED','WITHDRAWN') AND (
       NEW.content_sha256 IS DISTINCT FROM OLD.content_sha256 OR NEW.published_at IS DISTINCT FROM OLD.published_at
    OR NEW.published_by IS DISTINCT FROM OLD.published_by OR NEW.approved_by IS DISTINCT FROM OLD.approved_by
    OR NEW.approved_at IS DISTINCT FROM OLD.approved_at) THEN
    RAISE EXCEPTION 'statutory template % publication record is immutable', OLD.id USING ERRCODE = '55000';
  END IF;
  IF NEW.valid_to IS DISTINCT FROM OLD.valid_to AND NOT (
       OLD.status = 'PUBLISHED' AND NEW.status = 'PUBLISHED' AND NEW.valid_to IS NOT NULL
       AND (OLD.valid_to IS NULL OR NEW.valid_to < OLD.valid_to)) THEN
    RAISE EXCEPTION 'statutory template % validity can only be closed while published', OLD.id
      USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_guard BEFORE UPDATE OR DELETE ON saas.statutory_template
  FOR EACH ROW EXECUTE FUNCTION saas.tg_statutory_template_guard();

-- The SaaS runtime reads published templates (StatutoryTemplates SPI); the operator back-office authors them.
GRANT SELECT ON saas.statutory_template TO yhrm_app_saas;
GRANT SELECT, INSERT, UPDATE, DELETE ON saas.statutory_template TO yhrm_platform;

-- ---------------------------------------------------------------------------------------------- output file centre
CREATE TABLE saas.output_file_event (
  tenant_id        uuid NOT NULL,
  id               uuid NOT NULL DEFAULT sys.uuid_v7(),
  module           text NOT NULL,                        -- owner module of the file (pay)
  file_kind        text NOT NULL,                        -- BANK_PAYMENT_FILE | GL_JOURNAL | PIT_05KK_XML | ...
  file_id          uuid NOT NULL,                        -- soft ref to the owner module's file row
  legal_entity_id  uuid,                                 -- soft core.legal_entity
  action           text NOT NULL,                        -- DOWNLOADED | UPLOADED
  file_name        text,
  content_sha256   text,                                 -- checksum of the bytes served (DOWNLOADED)
  size_bytes       bigint,
  template_version text,                                 -- statutory template version the XML was validated against
  upload_target    text,                                 -- BANK | ETAX | ACCOUNTING (UPLOADED)
  uploaded_on      date,
  reference        text,                                 -- bank batch / eTax transaction reference
  step_up_ref      text,                                 -- acr / auth_time / token id of a step-up download, no PII
  actor_id         uuid,                                 -- core.user_account (soft)
  occurred_at      timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT output_file_event_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT output_file_event_action_ck CHECK (action IN ('DOWNLOADED','UPLOADED')),
  CONSTRAINT output_file_event_upload_ck CHECK (action <> 'UPLOADED' OR uploaded_on IS NOT NULL),
  CONSTRAINT output_file_event_target_ck CHECK (upload_target IS NULL OR upload_target IN ('BANK','ETAX','ACCOUNTING'))
);
CREATE INDEX output_file_event_file_ix ON saas.output_file_event (tenant_id, file_kind, file_id, occurred_at);
CREATE TRIGGER trg_append_only BEFORE UPDATE OR DELETE ON saas.output_file_event
  FOR EACH ROW EXECUTE FUNCTION sys.tg_forbid_change();
COMMENT ON TABLE saas.output_file_event IS
  '[T] Output file centre history (US-SAAS-052): downloads and upload marks of module-owned files. Append-only.';
COMMENT ON COLUMN saas.output_file_event.file_name IS 'pii:P1 file name (employer tax code / run number, no person)';
COMMENT ON COLUMN saas.output_file_event.content_sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.output_file_event.reference IS 'pii:P1 bank / eTax reference';
COMMENT ON COLUMN saas.output_file_event.step_up_ref IS 'pii:P1 authentication evidence (acr, auth_time, token id)';
COMMENT ON COLUMN saas.output_file_event.actor_id IS 'pii:P1 user account id';

CALL sys.enable_tenant_rls('saas.output_file_event');
CREATE POLICY platform_all ON saas.output_file_event FOR ALL TO yhrm_platform USING (true) WITH CHECK (true);
GRANT SELECT, INSERT ON saas.output_file_event TO yhrm_app_saas;
GRANT SELECT ON saas.output_file_event TO yhrm_platform;
