-- hr (Dev3 ppl-p2): offboarding hand-over (BR-PPL-062) and post-separation obligations (BR-PPL-076).
--   * hr.offboarding_asset          assets to return on leaving (laptop, card, uniform ...). GAP-065 proposes a
--                                   standing register hr.asset_assignment, not in the DDL: until it exists the list is
--                                   kept per separation (entered by HR / IT, or copied from the template's ASSET tasks).
--                                   A LOST / DAMAGED asset may lead to a material-liability case (BR-PPL-083).
--   * hr.offboarding_handover       the hand-over minutes (biên bản bàn giao): who takes over the work, the notes and
--                                   the signed scan in Core's document service. One per separation.
--   * hr.offboarding_exit_interview optional exit survey (khảo sát không bắt buộc): reason category, would-rejoin and
--                                   free answers (P2). One per separation; DECLINED is a valid outcome.
--   * hr.post_separation_obligation the employer's duties after the employment ends (Labour Code art. 48
--                                   [verify-legal]): close and return the SI book, return original documents, issue the
--                                   work confirmation, the PIT withholding certificate on request, and other items.
--                                   Due dates come from the legal parameter hr.post_separation.obligation_days.
-- The department clearances (IT, Finance, Admin) are CLEARANCE tasks of the OFFBOARDING checklist (V202612261200).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE TABLE hr.offboarding_asset (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  separation_id     uuid NOT NULL,
  employment_id     uuid NOT NULL,
  asset_category    text NOT NULL,
  asset_name        text NOT NULL,
  asset_tag         text,
  quantity          int NOT NULL DEFAULT 1,
  owner_role_code   text,
  return_due_date   date,
  status            text NOT NULL DEFAULT 'PENDING',
  returned_on       date,
  condition_note    text,
  value_amount      sys.money_amount,
  currency_code     sys.currency_code NOT NULL DEFAULT 'VND',
  liability_id      uuid,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT offboarding_asset_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT offboarding_asset_separation_fk FOREIGN KEY (tenant_id, separation_id) REFERENCES hr.separation (tenant_id, id),
  CONSTRAINT offboarding_asset_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT offboarding_asset_category_ck CHECK (asset_category IN ('IT_EQUIPMENT','ACCESS_CARD','KEY','UNIFORM',
                                                                     'VEHICLE','DOCUMENT','TOOL','OTHER')),
  CONSTRAINT offboarding_asset_status_ck CHECK (status IN ('PENDING','RETURNED','LOST','DAMAGED','WAIVED')),
  CONSTRAINT offboarding_asset_qty_ck CHECK (quantity BETWEEN 1 AND 10000),
  CONSTRAINT offboarding_asset_name_ck CHECK (length(btrim(asset_name)) BETWEEN 1 AND 200),
  CONSTRAINT offboarding_asset_returned_ck CHECK (status NOT IN ('RETURNED','DAMAGED') OR returned_on IS NOT NULL),
  CONSTRAINT offboarding_asset_value_ck CHECK (value_amount IS NULL OR value_amount >= 0)
);
CREATE INDEX offboarding_asset_separation_ix ON hr.offboarding_asset (tenant_id, separation_id);
COMMENT ON TABLE hr.offboarding_asset IS 'Assets to return when leaving (BR-PPL-062; GAP-065 register not built).';
COMMENT ON COLUMN hr.offboarding_asset.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.separation_id IS 'pii:P1 separation';
COMMENT ON COLUMN hr.offboarding_asset.employment_id IS 'pii:P1 employee';
COMMENT ON COLUMN hr.offboarding_asset.asset_category IS 'pii:P0 IT_EQUIPMENT | ACCESS_CARD | KEY | UNIFORM | VEHICLE | DOCUMENT | TOOL | OTHER';
COMMENT ON COLUMN hr.offboarding_asset.asset_name IS 'pii:P0 asset description';
COMMENT ON COLUMN hr.offboarding_asset.asset_tag IS 'pii:P0 asset tag / serial number';
COMMENT ON COLUMN hr.offboarding_asset.quantity IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.owner_role_code IS 'pii:P0 department receiving it back (IT, ADMIN ...)';
COMMENT ON COLUMN hr.offboarding_asset.return_due_date IS 'pii:P0 default = last working date';
COMMENT ON COLUMN hr.offboarding_asset.status IS 'pii:P0 PENDING | RETURNED | LOST | DAMAGED | WAIVED';
COMMENT ON COLUMN hr.offboarding_asset.returned_on IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.condition_note IS 'pii:P1 condition on return';
COMMENT ON COLUMN hr.offboarding_asset.value_amount IS 'pii:P1 book value (basis of a material-liability case)';
COMMENT ON COLUMN hr.offboarding_asset.currency_code IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.liability_id IS 'pii:P1 material-liability case opened for it (hr.liability_case, soft)';
COMMENT ON COLUMN hr.offboarding_asset.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_asset.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_asset.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_asset.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.offboarding_handover (
  tenant_id               uuid NOT NULL,
  id                      uuid NOT NULL DEFAULT sys.uuid_v7(),
  separation_id           uuid NOT NULL,
  employment_id           uuid NOT NULL,
  receiver_employment_id  uuid,
  handover_date           date,
  work_items              text,
  notes                   text,
  document_id             uuid,
  status                  text NOT NULL DEFAULT 'DRAFT',
  signed_at               timestamptz,
  created_at              timestamptz NOT NULL DEFAULT now(),
  created_by              uuid,
  updated_at              timestamptz NOT NULL DEFAULT now(),
  updated_by              uuid,
  version                 int NOT NULL DEFAULT 0,
  CONSTRAINT offboarding_handover_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT offboarding_handover_separation_uq UNIQUE (tenant_id, separation_id),
  CONSTRAINT offboarding_handover_separation_fk FOREIGN KEY (tenant_id, separation_id) REFERENCES hr.separation (tenant_id, id),
  CONSTRAINT offboarding_handover_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT offboarding_handover_receiver_fk FOREIGN KEY (tenant_id, receiver_employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT offboarding_handover_status_ck CHECK (status IN ('DRAFT','SIGNED')),
  CONSTRAINT offboarding_handover_signed_ck CHECK (status <> 'SIGNED' OR (document_id IS NOT NULL AND handover_date IS NOT NULL)),
  CONSTRAINT offboarding_handover_text_ck CHECK ((work_items IS NULL OR length(work_items) <= 8000)
                                                 AND (notes IS NULL OR length(notes) <= 4000))
);
COMMENT ON TABLE hr.offboarding_handover IS 'Hand-over minutes of a leaver (biên bản bàn giao, BR-PPL-062).';
COMMENT ON COLUMN hr.offboarding_handover.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.separation_id IS 'pii:P1 separation';
COMMENT ON COLUMN hr.offboarding_handover.employment_id IS 'pii:P1 leaver';
COMMENT ON COLUMN hr.offboarding_handover.receiver_employment_id IS 'pii:P1 colleague taking over the work';
COMMENT ON COLUMN hr.offboarding_handover.handover_date IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.work_items IS 'pii:P1 work, files and accounts handed over';
COMMENT ON COLUMN hr.offboarding_handover.notes IS 'pii:P1';
COMMENT ON COLUMN hr.offboarding_handover.document_id IS 'pii:P1 -> core.document (soft) signed minutes scan';
COMMENT ON COLUMN hr.offboarding_handover.status IS 'pii:P0 DRAFT | SIGNED';
COMMENT ON COLUMN hr.offboarding_handover.signed_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_handover.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_handover.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_handover.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.offboarding_exit_interview (
  tenant_id            uuid NOT NULL,
  id                   uuid NOT NULL DEFAULT sys.uuid_v7(),
  separation_id        uuid NOT NULL,
  employment_id        uuid NOT NULL,
  status               text NOT NULL DEFAULT 'INVITED',
  channel              text,
  reason_category      text,
  would_rejoin         boolean,
  satisfaction_score   smallint,
  answers              jsonb,
  conducted_by         uuid,
  submitted_at         timestamptz,
  created_at           timestamptz NOT NULL DEFAULT now(),
  created_by           uuid,
  updated_at           timestamptz NOT NULL DEFAULT now(),
  updated_by           uuid,
  version              int NOT NULL DEFAULT 0,
  CONSTRAINT offboarding_exit_interview_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT offboarding_exit_interview_separation_uq UNIQUE (tenant_id, separation_id),
  CONSTRAINT offboarding_exit_interview_separation_fk FOREIGN KEY (tenant_id, separation_id) REFERENCES hr.separation (tenant_id, id),
  CONSTRAINT offboarding_exit_interview_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT offboarding_exit_interview_status_ck CHECK (status IN ('INVITED','COMPLETED','DECLINED')),
  CONSTRAINT offboarding_exit_interview_channel_ck CHECK (channel IS NULL OR channel IN ('ESS','INTERVIEW')),
  CONSTRAINT offboarding_exit_interview_reason_ck CHECK (reason_category IS NULL OR reason_category IN
      ('COMPENSATION','CAREER','MANAGER','WORKLOAD','WORK_ENVIRONMENT','RELOCATION','PERSONAL','HEALTH','STUDY','OTHER')),
  CONSTRAINT offboarding_exit_interview_score_ck CHECK (satisfaction_score IS NULL OR satisfaction_score BETWEEN 1 AND 5),
  CONSTRAINT offboarding_exit_interview_answers_ck CHECK (answers IS NULL OR jsonb_typeof(answers) = 'object'),
  CONSTRAINT offboarding_exit_interview_done_ck CHECK (status <> 'COMPLETED' OR submitted_at IS NOT NULL)
);
COMMENT ON TABLE hr.offboarding_exit_interview IS 'Optional exit interview / survey (BR-PPL-062).';
COMMENT ON COLUMN hr.offboarding_exit_interview.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_exit_interview.id IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_exit_interview.separation_id IS 'pii:P1 separation';
COMMENT ON COLUMN hr.offboarding_exit_interview.employment_id IS 'pii:P1 leaver';
COMMENT ON COLUMN hr.offboarding_exit_interview.status IS 'pii:P0 INVITED | COMPLETED | DECLINED';
COMMENT ON COLUMN hr.offboarding_exit_interview.channel IS 'pii:P0 ESS (survey) | INTERVIEW (HR conducted)';
COMMENT ON COLUMN hr.offboarding_exit_interview.reason_category IS 'pii:P2 main reason for leaving';
COMMENT ON COLUMN hr.offboarding_exit_interview.would_rejoin IS 'pii:P2';
COMMENT ON COLUMN hr.offboarding_exit_interview.satisfaction_score IS 'pii:P2 1..5';
COMMENT ON COLUMN hr.offboarding_exit_interview.answers IS 'pii:P2 free answers (question code -> text); visible with hr.exit_interview.view only';
COMMENT ON COLUMN hr.offboarding_exit_interview.conducted_by IS 'pii:P1 user account of the interviewer';
COMMENT ON COLUMN hr.offboarding_exit_interview.submitted_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_exit_interview.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_exit_interview.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_exit_interview.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.offboarding_exit_interview.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.offboarding_exit_interview.version IS 'pii:P0 optimistic lock';

CREATE TABLE hr.post_separation_obligation (
  tenant_id         uuid NOT NULL,
  id                uuid NOT NULL DEFAULT sys.uuid_v7(),
  separation_id     uuid NOT NULL,
  employment_id     uuid NOT NULL,
  obligation_code   text NOT NULL,
  title             text,
  anchor            text NOT NULL DEFAULT 'TERMINATION',
  requested_on      date,
  due_date          date,
  status            text NOT NULL DEFAULT 'OPEN',
  done_on           date,
  document_id       uuid,
  note              text,
  last_reminded_on  date,
  created_at        timestamptz NOT NULL DEFAULT now(),
  created_by        uuid,
  updated_at        timestamptz NOT NULL DEFAULT now(),
  updated_by        uuid,
  version           int NOT NULL DEFAULT 0,
  CONSTRAINT post_separation_obligation_pk PRIMARY KEY (tenant_id, id),
  CONSTRAINT post_separation_obligation_separation_fk FOREIGN KEY (tenant_id, separation_id) REFERENCES hr.separation (tenant_id, id),
  CONSTRAINT post_separation_obligation_employment_fk FOREIGN KEY (tenant_id, employment_id) REFERENCES hr.employment (tenant_id, id),
  CONSTRAINT post_separation_obligation_code_ck CHECK (obligation_code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
  CONSTRAINT post_separation_obligation_anchor_ck CHECK (anchor IN ('TERMINATION','REQUEST')),
  CONSTRAINT post_separation_obligation_status_ck CHECK (status IN ('AWAITING_REQUEST','OPEN','DONE','WAIVED','CANCELLED')),
  CONSTRAINT post_separation_obligation_done_ck CHECK (status <> 'DONE' OR done_on IS NOT NULL),
  CONSTRAINT post_separation_obligation_waive_ck CHECK (status <> 'WAIVED' OR note IS NOT NULL),
  CONSTRAINT post_separation_obligation_request_ck CHECK (anchor <> 'REQUEST' OR status IN ('AWAITING_REQUEST','CANCELLED')
                                                          OR requested_on IS NOT NULL)
);
CREATE UNIQUE INDEX post_separation_obligation_uq ON hr.post_separation_obligation (tenant_id, separation_id, obligation_code)
  WHERE status <> 'CANCELLED';
CREATE INDEX post_separation_obligation_due_ix ON hr.post_separation_obligation (tenant_id, due_date) WHERE status = 'OPEN';
COMMENT ON TABLE hr.post_separation_obligation IS
  'Employer duties after the employment ends (BR-PPL-076; Labour Code art. 48 [verify-legal]).';
COMMENT ON COLUMN hr.post_separation_obligation.tenant_id IS 'pii:P0';
COMMENT ON COLUMN hr.post_separation_obligation.id IS 'pii:P0';
COMMENT ON COLUMN hr.post_separation_obligation.separation_id IS 'pii:P1 separation';
COMMENT ON COLUMN hr.post_separation_obligation.employment_id IS 'pii:P1 former employee';
COMMENT ON COLUMN hr.post_separation_obligation.obligation_code IS 'pii:P0 SI_BOOK_RETURN | ORIGINAL_DOCS_RETURN | WORK_CONFIRMATION | PIT_WITHHOLDING_CERT | tenant code';
COMMENT ON COLUMN hr.post_separation_obligation.title IS 'pii:P0 title of a tenant-defined obligation';
COMMENT ON COLUMN hr.post_separation_obligation.anchor IS 'pii:P0 TERMINATION (due from the termination date) | REQUEST (due from the former employee''s request)';
COMMENT ON COLUMN hr.post_separation_obligation.requested_on IS 'pii:P0 request date (REQUEST obligations)';
COMMENT ON COLUMN hr.post_separation_obligation.due_date IS 'pii:P0 statutory due date (legal parameter hr.post_separation.obligation_days)';
COMMENT ON COLUMN hr.post_separation_obligation.status IS 'pii:P0 AWAITING_REQUEST | OPEN | DONE | WAIVED | CANCELLED';
COMMENT ON COLUMN hr.post_separation_obligation.done_on IS 'pii:P0';
COMMENT ON COLUMN hr.post_separation_obligation.document_id IS 'pii:P1 -> core.document (soft) proof (hand-over receipt, issued confirmation)';
COMMENT ON COLUMN hr.post_separation_obligation.note IS 'pii:P1';
COMMENT ON COLUMN hr.post_separation_obligation.last_reminded_on IS 'pii:P0 last overdue reminder day';
COMMENT ON COLUMN hr.post_separation_obligation.created_at IS 'pii:P0';
COMMENT ON COLUMN hr.post_separation_obligation.created_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.post_separation_obligation.updated_at IS 'pii:P0';
COMMENT ON COLUMN hr.post_separation_obligation.updated_by IS 'pii:P1 user account';
COMMENT ON COLUMN hr.post_separation_obligation.version IS 'pii:P0 optimistic lock';

DO $$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['hr.offboarding_asset','hr.offboarding_handover','hr.offboarding_exit_interview',
                           'hr.post_separation_obligation']
  LOOP
    CALL sys.enable_tenant_rls(t::regclass);
    CALL audit.attach_row_audit(t::regclass);
    CALL sys.attach_touch_trigger(t::regclass);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE ON hr.offboarding_asset, hr.offboarding_handover, hr.offboarding_exit_interview,
  hr.post_separation_obligation TO yhrm_app_hr;
