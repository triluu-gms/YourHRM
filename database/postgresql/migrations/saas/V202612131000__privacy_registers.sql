-- saas: privacy and compliance registers (EP-SAAS-06; BR-SAAS-079/080/081/083/084; PDPL 2025, Decree 13/2023
-- [verify-legal]). The personal-data inventory itself is code-declared by the modules (shared.common.privacy
-- PersonalDataCatalogue) and needs no table; this file adds what the 001 baseline lacks:
--   * versioned consent notices per purpose and tenant-defined purposes (BR-SAAS-080, US-SAAS-040),
--   * the DSR workflow columns (channel, identity verification, decision, evidence, export archive; BR-SAAS-081),
--   * the vendor breach-incident register and the per-tenant notification rows (BR-SAAS-084, DESIGN §7.1
--     "security_incident" not yet in DDL).
SET lock_timeout = '3s';

-- -----------------------------------------------------------------------------------------------------------------
-- Consent purposes defined by the tenant (module purposes, e.g. hr.religion, are declared in code)  [T]
-- -----------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.consent_purpose (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  purpose_code  text NOT NULL,
  subject_type  text NOT NULL DEFAULT 'PERSON',
  name_vi       text NOT NULL,
  name_en       text,
  is_active     boolean NOT NULL DEFAULT true,
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  CONSTRAINT consent_purpose_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT consent_purpose_uq UNIQUE (tenant_id, purpose_code),
  CONSTRAINT consent_purpose_code_ck CHECK (purpose_code ~ '^tenant\.[a-z0-9_]+$'),
  CONSTRAINT consent_purpose_subject_ck CHECK (subject_type IN ('PERSON','CANDIDATE'))
);
COMMENT ON TABLE saas.consent_purpose IS
  '[T] Consent purposes a tenant adds to the module-declared ones (BR-SAAS-080). Codes start with tenant.';
COMMENT ON COLUMN saas.consent_purpose.purpose_code IS 'pii:P0';
COMMENT ON COLUMN saas.consent_purpose.subject_type IS 'pii:P0';
COMMENT ON COLUMN saas.consent_purpose.name_vi IS 'pii:P0';
COMMENT ON COLUMN saas.consent_purpose.name_en IS 'pii:P0';
COMMENT ON COLUMN saas.consent_purpose.is_active IS 'pii:P0';
COMMENT ON COLUMN saas.consent_purpose.created_by IS 'pii:P1 core.user_account (soft)';

-- -----------------------------------------------------------------------------------------------------------------
-- Versioned consent / privacy notices per purpose  [T]
-- -----------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.consent_notice (
  tenant_id          uuid NOT NULL,
  id                 uuid NOT NULL DEFAULT sys.uuid_v7(),
  purpose_code       text NOT NULL,
  version_no         int NOT NULL,
  title_vi           text NOT NULL,
  title_en           text,
  body_vi            text NOT NULL,
  body_en            text,
  valid_from         date NOT NULL,
  requires_reconsent boolean NOT NULL DEFAULT false,
  status             text NOT NULL DEFAULT 'DRAFT',
  published_at       timestamptz,
  published_by       uuid,
  created_at         timestamptz NOT NULL DEFAULT now(),
  created_by         uuid,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int NOT NULL DEFAULT 0,
  CONSTRAINT consent_notice_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT consent_notice_uq UNIQUE (tenant_id, purpose_code, version_no),
  CONSTRAINT consent_notice_status_ck CHECK (status IN ('DRAFT','PUBLISHED')),
  CONSTRAINT consent_notice_published_ck CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL))
);
CREATE INDEX consent_notice_current_ix ON saas.consent_notice (tenant_id, purpose_code, status, valid_from);
COMMENT ON TABLE saas.consent_notice IS
  '[T] Consent / privacy notice text per purpose, vi/en, versioned (BR-SAAS-080, US-SAAS-040). A PUBLISHED version '
  'is immutable; consent_record.notice_version = version_no. requires_reconsent: earlier consents stop counting once '
  'this version is in effect.';
COMMENT ON COLUMN saas.consent_notice.purpose_code IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.version_no IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.title_vi IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.title_en IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.body_vi IS 'pii:P0 notice text';
COMMENT ON COLUMN saas.consent_notice.body_en IS 'pii:P0 notice text';
COMMENT ON COLUMN saas.consent_notice.valid_from IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.requires_reconsent IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.status IS 'pii:P0';
COMMENT ON COLUMN saas.consent_notice.published_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.consent_notice.created_by IS 'pii:P1 core.user_account (soft)';

-- One current (GIVEN) consent per subject and purpose; a withdrawal closes it, a new consent is a new row.
CREATE UNIQUE INDEX consent_record_given_uq ON saas.consent_record (tenant_id, subject_type, subject_id, purpose_code)
  WHERE status = 'GIVEN';
ALTER TABLE saas.consent_record ADD COLUMN recorded_by uuid;
ALTER TABLE saas.consent_record ADD COLUMN withdrawn_channel text;
COMMENT ON COLUMN saas.consent_record.subject_id IS 'pii:P1 hr.person / rec.candidate (soft)';
COMMENT ON COLUMN saas.consent_record.recorded_by IS 'pii:P1 core.user_account that recorded it (soft)';
COMMENT ON COLUMN saas.consent_record.withdrawn_channel IS 'pii:P0 ESS | DPO | PAPER';

-- -----------------------------------------------------------------------------------------------------------------
-- DSR workflow (BR-SAAS-081, US-SAAS-042/043)
-- -----------------------------------------------------------------------------------------------------------------
ALTER TABLE saas.data_subject_request
  ADD COLUMN channel             text,
  ADD COLUMN purpose_code        text,
  ADD COLUMN description         text,
  ADD COLUMN verification_method text,
  ADD COLUMN verified_at         timestamptz,
  ADD COLUMN verified_by         uuid,
  ADD COLUMN decided_at          timestamptz,
  ADD COLUMN decided_by          uuid,
  ADD COLUMN decision_note       text,
  ADD COLUMN deadline_days       int,
  ADD COLUMN deadline_pack_version bigint,
  ADD COLUMN opened_event_id     uuid,
  ADD COLUMN export_object_key   text,
  ADD COLUMN export_sha256       text,
  ADD COLUMN evidence            jsonb NOT NULL DEFAULT '[]'::jsonb,
  ADD COLUMN completed_at        timestamptz,
  ADD COLUMN completed_by        uuid,
  ADD COLUMN created_by          uuid;
ALTER TABLE saas.data_subject_request ADD CONSTRAINT dsr_channel_ck
  CHECK (channel IS NULL OR channel IN ('ESS','DPO','EMAIL','PAPER')) NOT VALID;
ALTER TABLE saas.data_subject_request VALIDATE CONSTRAINT dsr_channel_ck;
ALTER TABLE saas.data_subject_request ADD CONSTRAINT dsr_subject_ck
  CHECK (subject_type IN ('PERSON','CANDIDATE')) NOT VALID;
ALTER TABLE saas.data_subject_request VALIDATE CONSTRAINT dsr_subject_ck;
CREATE INDEX dsr_due_ix ON saas.data_subject_request (tenant_id, status, due_at);
CREATE INDEX dsr_subject_ix ON saas.data_subject_request (tenant_id, subject_type, subject_id);
COMMENT ON COLUMN saas.data_subject_request.subject_type IS 'pii:P0';
COMMENT ON COLUMN saas.data_subject_request.subject_id IS 'pii:P1 hr.person / rec.candidate (soft)';
COMMENT ON COLUMN saas.data_subject_request.request_type IS 'pii:P0';
COMMENT ON COLUMN saas.data_subject_request.due_at IS
  'pii:P0 received_at + PRIVACY.DSR.RESPONSE_DAYS (legal parameter, [verify-legal])';
COMMENT ON COLUMN saas.data_subject_request.fanout_status IS
  'pii:P0 per module handler: {"hr":{"status":"DONE|RETAINED_LEGAL|REFUSED|NOT_APPLICABLE|PENDING|FAILED",...}}';
COMMENT ON COLUMN saas.data_subject_request.evidence_doc_id IS 'pii:P0 core.document (soft)';
COMMENT ON COLUMN saas.data_subject_request.channel IS 'pii:P0 ESS | DPO | EMAIL | PAPER';
COMMENT ON COLUMN saas.data_subject_request.purpose_code IS 'pii:P0 WITHDRAW_CONSENT: purpose (null = every purpose)';
COMMENT ON COLUMN saas.data_subject_request.description IS 'pii:P2 free text of the subject / DPO';
COMMENT ON COLUMN saas.data_subject_request.verification_method IS 'pii:P0 AUTHENTICATED_SESSION | ID_DOCUMENT | IN_PERSON ...';
COMMENT ON COLUMN saas.data_subject_request.verified_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.data_subject_request.decided_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.data_subject_request.decision_note IS 'pii:P1';
COMMENT ON COLUMN saas.data_subject_request.deadline_days IS 'pii:P0 PRIVACY.DSR.RESPONSE_DAYS used';
COMMENT ON COLUMN saas.data_subject_request.deadline_pack_version IS 'pii:P0 legal pack version of deadline_days';
COMMENT ON COLUMN saas.data_subject_request.opened_event_id IS 'pii:P0 saas.DataSubjectRequestOpened outbox id';
COMMENT ON COLUMN saas.data_subject_request.export_object_key IS 'pii:P0 object key of the export archive';
COMMENT ON COLUMN saas.data_subject_request.export_sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.data_subject_request.evidence IS 'pii:P1 completion evidence entries (no personal data values)';
COMMENT ON COLUMN saas.data_subject_request.completed_by IS 'pii:P1 core.user_account (soft)';
COMMENT ON COLUMN saas.data_subject_request.created_by IS 'pii:P1 core.user_account (soft)';

-- -----------------------------------------------------------------------------------------------------------------
-- Breach incident register (vendor security officer, BR-SAAS-084, US-SAAS-045)  [P]
-- -----------------------------------------------------------------------------------------------------------------
CREATE TABLE saas.security_incident (
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  title                   text NOT NULL,
  description             text,
  severity                text NOT NULL,
  status                  text NOT NULL DEFAULT 'DETECTED',
  is_personal_data_breach boolean NOT NULL DEFAULT true,
  data_categories         text[] NOT NULL DEFAULT '{}',
  affected_subjects_estimate int,
  detected_at             timestamptz NOT NULL,
  confirmed_at            timestamptz,
  contained_at            timestamptz,
  closed_at               timestamptz,
  tenant_notice_due_at    timestamptz,
  authority_notice_due_at timestamptz NOT NULL,
  authority_notified_at   timestamptz,
  authority_reference     text,
  deadline_pack_version   bigint,
  checklist               jsonb NOT NULL DEFAULT '{}'::jsonb,
  evidence                jsonb NOT NULL DEFAULT '[]'::jsonb,
  timeline                jsonb NOT NULL DEFAULT '[]'::jsonb,
  reported_by             uuid,
  created_at              timestamptz NOT NULL DEFAULT now(),
  updated_at              timestamptz NOT NULL DEFAULT now(),
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT security_incident_pk PRIMARY KEY (id),
  CONSTRAINT security_incident_severity_ck CHECK (severity IN ('LOW','MEDIUM','HIGH','CRITICAL')),
  CONSTRAINT security_incident_status_ck CHECK (status IN ('DETECTED','CONFIRMED','CONTAINED','CLOSED','NOT_A_BREACH'))
);
CREATE TRIGGER trg_touch BEFORE UPDATE ON saas.security_incident FOR EACH ROW EXECUTE FUNCTION sys.tg_touch_platform();
COMMENT ON TABLE saas.security_incident IS
  '[P] Vendor breach-incident register (BR-SAAS-084): severity, affected tenants (security_incident_tenant), data '
  'categories, timeline, the authority notice deadline (detected_at + PRIVACY.BREACH.AUTHORITY_NOTICE_HOURS) and the '
  'tenant notice target (confirmed_at + PRIVACY.BREACH.TENANT_NOTICE_HOURS), both [verify-legal]. Operator only.';
COMMENT ON COLUMN saas.security_incident.title IS 'pii:P1 no personal data';
COMMENT ON COLUMN saas.security_incident.description IS 'pii:P1 no personal data';
COMMENT ON COLUMN saas.security_incident.severity IS 'pii:P0';
COMMENT ON COLUMN saas.security_incident.status IS 'pii:P0';
COMMENT ON COLUMN saas.security_incident.is_personal_data_breach IS 'pii:P0';
COMMENT ON COLUMN saas.security_incident.data_categories IS 'pii:P0 inventory category codes';
COMMENT ON COLUMN saas.security_incident.affected_subjects_estimate IS 'pii:P0';
COMMENT ON COLUMN saas.security_incident.authority_reference IS 'pii:P1';
COMMENT ON COLUMN saas.security_incident.checklist IS 'pii:P0 notification checklist item -> done at';
COMMENT ON COLUMN saas.security_incident.evidence IS 'pii:P1 evidence references (object keys, ticket ids)';
COMMENT ON COLUMN saas.security_incident.timeline IS 'pii:P1 timeline entries';
COMMENT ON COLUMN saas.security_incident.reported_by IS 'pii:P1 operator id';

CREATE TABLE saas.security_incident_tenant (
  tenant_id     uuid NOT NULL,
  incident_id   uuid NOT NULL,
  summary       jsonb NOT NULL,
  notice_due_at timestamptz,
  notified_at   timestamptz,
  notified_by   uuid,
  notice_channel text,
  notice_text   text,
  created_at    timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT security_incident_tenant_pk PRIMARY KEY (tenant_id, incident_id),
  CONSTRAINT security_incident_tenant_incident_fk FOREIGN KEY (incident_id) REFERENCES saas.security_incident (id)
);
COMMENT ON TABLE saas.security_incident_tenant IS
  '[T] A tenant affected by a security incident, with the snapshot the tenant may see (summary) and when it was '
  'notified (target <= 24 h after confirmation [verify-legal]). The tenant reads its own rows only.';
COMMENT ON COLUMN saas.security_incident_tenant.summary IS 'pii:P0 title, severity, categories, dates (no personal data)';
COMMENT ON COLUMN saas.security_incident_tenant.notified_by IS 'pii:P1 operator id';
COMMENT ON COLUMN saas.security_incident_tenant.notice_channel IS 'pii:P0 EMAIL | PHONE | IN_APP';
COMMENT ON COLUMN saas.security_incident_tenant.notice_text IS 'pii:P0 rendered notice sent to the tenant';

-- -----------------------------------------------------------------------------------------------------------------
-- RLS + grants
-- -----------------------------------------------------------------------------------------------------------------
DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['saas.consent_purpose','saas.consent_notice','saas.security_incident_tenant']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    EXECUTE format('DROP POLICY IF EXISTS platform_all ON %s', t);
    EXECUTE format('CREATE POLICY platform_all ON %s FOR ALL TO yhrm_platform USING (true) WITH CHECK (true)', t);
  END LOOP;
END $$;
CALL sys.attach_touch_trigger('saas.consent_notice');

GRANT SELECT, INSERT, UPDATE ON saas.consent_purpose, saas.consent_notice TO yhrm_app_saas;
GRANT SELECT ON saas.security_incident_tenant TO yhrm_app_saas;
GRANT SELECT, INSERT, UPDATE ON saas.consent_purpose, saas.consent_notice, saas.security_incident,
      saas.security_incident_tenant TO yhrm_platform;
-- retention register: global (sentinel) rows are maintained by the operator back-office (US-SAAS-039).
GRANT DELETE ON saas.retention_policy TO yhrm_platform;

-- ISO-8601 text of a retention interval (P10Y, P6M, P30D, P5Y6M ...) for the API; NULL stays NULL.
CREATE OR REPLACE FUNCTION saas.retention_iso(p interval)
RETURNS text LANGUAGE sql IMMUTABLE PARALLEL SAFE
AS $$
  SELECT CASE WHEN p IS NULL THEN NULL
              WHEN p = interval '0' THEN 'P0D'
              ELSE 'P' || coalesce(nullif(extract(year from p)::int, 0)::text || 'Y', '')
                       || coalesce(nullif(extract(month from p)::int, 0)::text || 'M', '')
                       || coalesce(nullif(extract(day from p)::int, 0)::text || 'D', '')
         END
$$;
GRANT EXECUTE ON FUNCTION saas.retention_iso(interval) TO yhrm_app_saas, yhrm_platform;
