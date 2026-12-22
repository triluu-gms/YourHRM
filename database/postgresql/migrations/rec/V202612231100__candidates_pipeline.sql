-- rec (Dev2, BRD 05 §4.4/§4.5): tables the baseline 006_rec.sql does not have for candidates and the pipeline.
--
-- * rec.candidate.tags              BR-REC-021 "tags" of a candidate (free labels, faceted search BR-REC-025).
-- * rec.talent_pool / _member       BR-REC-024 named talent pools; membership only while the candidate's TALENT_POOL
--                                   consent is valid (checked through saas hasConsent() by the service, never cached).
-- * rec.reason_code                 BR-REC-029 configurable rejection / withdrawal reason codes (tenant list; built-in
--                                   defaults apply while a tenant has none of a kind).
-- * rec.candidate_message_template  BR-REC-030 tenant-editable bilingual candidate templates (VI required, EN optional).
-- * rec.candidate_message           BR-REC-030 every candidate message, logged on the candidate timeline. No rendered
--                                   body is stored (it carries the candidate's name / contact): template + locale only.
-- * rec.candidate_merge             BR-REC-023 / RK-06 audited, human-confirmed merge, reversible for 30 days: what was
--                                   moved from the merged profile to the survivor.
--
-- All tenant tables: PK (tenant_id, id), RLS ENABLE + FORCE, row audit, touch trigger on mutable tables, grants to
-- yhrm_app_rec only.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.candidate ADD COLUMN tags text[] NOT NULL DEFAULT '{}';
COMMENT ON COLUMN rec.candidate.tags IS 'pii:P1 recruiter labels (BR-REC-021/025); never personal data';

-- ----------------------------------------------------------------------------- talent pools (BR-REC-024)
CREATE TABLE rec.talent_pool (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  code          text NOT NULL,
  name_vi       text NOT NULL,
  name_en       text,
  description   text,
  status        text NOT NULL DEFAULT 'ACTIVE',
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    uuid,
  version       int NOT NULL DEFAULT 0,
  CONSTRAINT talent_pool_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT talent_pool_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT talent_pool_status_ck CHECK (status IN ('ACTIVE','INACTIVE'))
);
COMMENT ON TABLE rec.talent_pool IS 'BR-REC-024 named talent pools of a tenant (Q-05: no group sharing yet).';
COMMENT ON COLUMN rec.talent_pool.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.id IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.code IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.name_vi IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.name_en IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.description IS 'pii:P1 no personal data';
COMMENT ON COLUMN rec.talent_pool.status IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool.version IS 'pii:P0';

CREATE TABLE rec.talent_pool_member (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  talent_pool_id  uuid NOT NULL,
  candidate_id    uuid NOT NULL,
  tags            text[] NOT NULL DEFAULT '{}',
  added_by        uuid,                                    -- soft core.user_account
  added_at        timestamptz NOT NULL DEFAULT now(),
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT talent_pool_member_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT talent_pool_member_pool_fk FOREIGN KEY (tenant_id, talent_pool_id) REFERENCES rec.talent_pool (tenant_id, id),
  CONSTRAINT talent_pool_member_candidate_fk FOREIGN KEY (tenant_id, candidate_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT talent_pool_member_uq UNIQUE (tenant_id, talent_pool_id, candidate_id)
);
CREATE INDEX talent_pool_member_candidate_ix ON rec.talent_pool_member (tenant_id, candidate_id);
CREATE INDEX talent_pool_member_tags_gix ON rec.talent_pool_member USING gin (tags);
COMMENT ON TABLE rec.talent_pool_member IS
  'BR-REC-024 a candidate in a pool. Added only with valid TALENT_POOL consent (saas hasConsent()); the anonymiser '
  'and the consent-withdrawal handler delete the rows.';
COMMENT ON COLUMN rec.talent_pool_member.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.id IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.talent_pool_id IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.candidate_id IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool_member.tags IS 'pii:P1 recruiter labels, no personal data';
COMMENT ON COLUMN rec.talent_pool_member.added_by IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool_member.added_at IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool_member.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.talent_pool_member.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.talent_pool_member.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- reason codes (BR-REC-029)
CREATE TABLE rec.reason_code (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  kind          text NOT NULL,
  code          text NOT NULL,
  name_vi       text NOT NULL,
  name_en       text,
  is_active     boolean NOT NULL DEFAULT true,
  sort_order    int NOT NULL DEFAULT 0,
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    uuid,
  version       int NOT NULL DEFAULT 0,
  CONSTRAINT reason_code_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT reason_code_uq UNIQUE (tenant_id, kind, code),
  CONSTRAINT reason_code_kind_ck CHECK (kind IN ('REJECTION','WITHDRAWAL')),
  CONSTRAINT reason_code_code_ck CHECK (code ~ '^[A-Z0-9_]{1,40}$')
);
COMMENT ON TABLE rec.reason_code IS 'BR-REC-029 tenant list of rejection / withdrawal reasons (built-in defaults until a tenant adds its own).';
COMMENT ON COLUMN rec.reason_code.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.id IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.kind IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.code IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.name_vi IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.name_en IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.is_active IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.sort_order IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.reason_code.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.reason_code.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.reason_code.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- communications (BR-REC-030)
CREATE TABLE rec.candidate_message_template (
  tenant_id     uuid NOT NULL,
  id            uuid NOT NULL DEFAULT sys.uuid_v7(),
  code          text NOT NULL,
  purpose       text NOT NULL,
  channel       text NOT NULL DEFAULT 'EMAIL',
  subject_vi    text,
  body_vi       text NOT NULL,
  subject_en    text,
  body_en       text,
  is_active     boolean NOT NULL DEFAULT true,
  created_at    timestamptz NOT NULL DEFAULT now(),
  created_by    uuid,
  updated_at    timestamptz NOT NULL DEFAULT now(),
  updated_by    uuid,
  version       int NOT NULL DEFAULT 0,
  CONSTRAINT candidate_message_template_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT candidate_message_template_code_uq UNIQUE (tenant_id, code),
  CONSTRAINT candidate_message_template_purpose_ck CHECK (purpose IN ('ACKNOWLEDGEMENT','INVITATION','REJECTION',
                                                                      'OFFER','GENERAL')),
  CONSTRAINT candidate_message_template_channel_ck CHECK (channel IN ('EMAIL','SMS','ZALO_OA')),
  CONSTRAINT candidate_message_template_email_ck CHECK (channel <> 'EMAIL' OR subject_vi IS NOT NULL),
  CONSTRAINT candidate_message_template_en_ck CHECK (body_en IS NOT NULL OR subject_en IS NULL)
);
COMMENT ON TABLE rec.candidate_message_template IS
  'BR-REC-030 tenant-editable bilingual candidate templates. Placeholders {{candidateName}}, {{openingTitle}}, '
  '{{companyName}}, {{stageName}}; rendered at send time, never stored.';
COMMENT ON COLUMN rec.candidate_message_template.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.code IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.purpose IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.channel IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.subject_vi IS 'pii:P0 template text';
COMMENT ON COLUMN rec.candidate_message_template.body_vi IS 'pii:P0 template text';
COMMENT ON COLUMN rec.candidate_message_template.subject_en IS 'pii:P0 template text';
COMMENT ON COLUMN rec.candidate_message_template.body_en IS 'pii:P0 template text';
COMMENT ON COLUMN rec.candidate_message_template.is_active IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message_template.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message_template.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message_template.version IS 'pii:P0';

CREATE TABLE rec.candidate_message (
  tenant_id       uuid NOT NULL,
  id              uuid NOT NULL DEFAULT sys.uuid_v7(),
  candidate_id    uuid NOT NULL,
  application_id  uuid,
  template_id     uuid,
  template_code   text NOT NULL,
  purpose         text NOT NULL,
  channel         text NOT NULL,
  locale          text NOT NULL,
  status          text NOT NULL DEFAULT 'QUEUED',
  failure_code    text,
  gateway_ref     text,
  is_bulk         boolean NOT NULL DEFAULT false,
  sent_by         uuid,                                       -- soft core.user_account (NULL = system)
  sent_at         timestamptz NOT NULL DEFAULT now(),
  created_at      timestamptz NOT NULL DEFAULT now(),
  created_by      uuid,
  updated_at      timestamptz NOT NULL DEFAULT now(),
  updated_by      uuid,
  version         int NOT NULL DEFAULT 0,
  CONSTRAINT candidate_message_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT candidate_message_candidate_fk FOREIGN KEY (tenant_id, candidate_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT candidate_message_application_fk FOREIGN KEY (tenant_id, candidate_id, application_id)
    REFERENCES rec.application (tenant_id, candidate_id, id) ON UPDATE CASCADE,
  CONSTRAINT candidate_message_template_fk FOREIGN KEY (tenant_id, template_id) REFERENCES rec.candidate_message_template (tenant_id, id),
  CONSTRAINT candidate_message_channel_ck CHECK (channel IN ('EMAIL','SMS','ZALO_OA')),
  CONSTRAINT candidate_message_locale_ck CHECK (locale IN ('vi-VN','en-US')),
  CONSTRAINT candidate_message_status_ck CHECK (status IN ('QUEUED','SENT','FAILED','SKIPPED'))
);
CREATE INDEX candidate_message_candidate_ix ON rec.candidate_message (tenant_id, candidate_id, sent_at);
CREATE INDEX candidate_message_application_ix ON rec.candidate_message (tenant_id, application_id) WHERE application_id IS NOT NULL;
COMMENT ON TABLE rec.candidate_message IS
  'BR-REC-030 timeline log of every candidate message (template + locale + delivery status; no rendered body, no address).';
COMMENT ON COLUMN rec.candidate_message.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.candidate_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message.application_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message.template_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.template_code IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.purpose IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.channel IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.locale IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.status IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.failure_code IS 'pii:P0 technical code only';
COMMENT ON COLUMN rec.candidate_message.gateway_ref IS 'pii:P0 delivery job id of the gateway';
COMMENT ON COLUMN rec.candidate_message.is_bulk IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.sent_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message.sent_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_message.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_message.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- merge (BR-REC-023, RK-06)
CREATE TABLE rec.candidate_merge (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  survivor_id             uuid NOT NULL,
  merged_id               uuid NOT NULL,
  moved_application_ids   uuid[] NOT NULL DEFAULT '{}',
  moved_file_ids          uuid[] NOT NULL DEFAULT '{}',
  moved_message_ids       uuid[] NOT NULL DEFAULT '{}',
  moved_pool_member_ids   uuid[] NOT NULL DEFAULT '{}',
  match_reasons           text[] NOT NULL DEFAULT '{}',
  merged_by               uuid NOT NULL,                      -- human confirmation (RK-06)
  merged_at               timestamptz NOT NULL DEFAULT now(),
  reverted_by             uuid,
  reverted_at             timestamptz,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT candidate_merge_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT candidate_merge_survivor_fk FOREIGN KEY (tenant_id, survivor_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT candidate_merge_merged_fk FOREIGN KEY (tenant_id, merged_id) REFERENCES rec.candidate (tenant_id, id),
  CONSTRAINT candidate_merge_self_ck CHECK (survivor_id <> merged_id),
  CONSTRAINT candidate_merge_revert_ck CHECK ((reverted_at IS NULL) = (reverted_by IS NULL))
);
CREATE UNIQUE INDEX candidate_merge_live_uq ON rec.candidate_merge (tenant_id, merged_id) WHERE reverted_at IS NULL;
COMMENT ON TABLE rec.candidate_merge IS
  'BR-REC-023 / RK-06 human-confirmed merge of two candidate profiles: what moved to the survivor, so the merge can be '
  'reverted within 30 days. Also audited (audit.audit_event).';
COMMENT ON COLUMN rec.candidate_merge.tenant_id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.id IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.survivor_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.merged_id IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.moved_application_ids IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.moved_file_ids IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.moved_message_ids IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.moved_pool_member_ids IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.match_reasons IS 'pii:P0 EMAIL / PHONE / ID_DOC / NAME_DOB';
COMMENT ON COLUMN rec.candidate_merge.merged_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.merged_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.reverted_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.reverted_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.created_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.created_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.updated_at IS 'pii:P0';
COMMENT ON COLUMN rec.candidate_merge.updated_by IS 'pii:P1';
COMMENT ON COLUMN rec.candidate_merge.version IS 'pii:P0';

-- ----------------------------------------------------------------------------- RLS, audit, touch, grants
CALL sys.enable_tenant_rls('rec.talent_pool'::regclass);
CALL sys.enable_tenant_rls('rec.talent_pool_member'::regclass);
CALL sys.enable_tenant_rls('rec.reason_code'::regclass);
CALL sys.enable_tenant_rls('rec.candidate_message_template'::regclass);
CALL sys.enable_tenant_rls('rec.candidate_message'::regclass);
CALL sys.enable_tenant_rls('rec.candidate_merge'::regclass);

CALL audit.attach_row_audit('rec.talent_pool'::regclass);
CALL audit.attach_row_audit('rec.talent_pool_member'::regclass);
CALL audit.attach_row_audit('rec.reason_code'::regclass);
CALL audit.attach_row_audit('rec.candidate_message_template'::regclass);
CALL audit.attach_row_audit('rec.candidate_message'::regclass);
CALL audit.attach_row_audit('rec.candidate_merge'::regclass);

CALL sys.attach_touch_trigger('rec.talent_pool'::regclass);
CALL sys.attach_touch_trigger('rec.talent_pool_member'::regclass);
CALL sys.attach_touch_trigger('rec.reason_code'::regclass);
CALL sys.attach_touch_trigger('rec.candidate_message_template'::regclass);
CALL sys.attach_touch_trigger('rec.candidate_message'::regclass);
CALL sys.attach_touch_trigger('rec.candidate_merge'::regclass);

GRANT SELECT, INSERT, UPDATE ON rec.talent_pool, rec.talent_pool_member, rec.reason_code,
  rec.candidate_message_template, rec.candidate_message, rec.candidate_merge TO yhrm_app_rec;
GRANT DELETE ON rec.talent_pool_member TO yhrm_app_rec;
