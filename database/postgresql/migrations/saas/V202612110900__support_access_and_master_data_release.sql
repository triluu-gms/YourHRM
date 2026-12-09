-- saas: operator back-office and support access (EP-SAAS-03; BR-SAAS-032/033/034/037/085).
--
-- 1. saas.support_grant gets the lifecycle columns of US-SAAS-016/017: the operator's reason and name, the requested
--    duration (the window starts when the tenant approves), the Core workflow instance (saas.SUPPORT_GRANT), the
--    decision, first use, end and the session summary sent to the tenant. Module codes are the permission prefixes
--    Core grants in a support session (core, ppl, att, pay, rec, saas).
-- 2. saas.master_data_release: the back-office side of the global master-data release (US-SAAS-014/015). Drafted,
--    reviewed by a second operator (four eyes), then loaded into Core's global store through Core's loader, which
--    writes core.master_data_release and publishes core.MasterDataReleased. Platform table, no tenant.
-- 3. Hash chain of saas.platform_audit_event (US-SAAS-020): chain head, canonical form, seal and verify functions
--    with the same mechanics as audit.seal_batch (002_core.sql), run by yhrm_audit_sealer; a guard keeps the table
--    append-only (no DELETE, sealed rows frozen, only the seal columns may be written).
SET lock_timeout = '3s';

-- ------------------------------------------------------------------------------------------------- support grants
ALTER TABLE saas.support_grant
  ADD COLUMN reason            text,
  ADD COLUMN operator_display  text,
  ADD COLUMN requested_hours   int,
  ADD COLUMN workflow_instance_id uuid,
  ADD COLUMN decided_by        uuid,
  ADD COLUMN decided_at        timestamptz,
  ADD COLUMN decision_note     text,
  ADD COLUMN first_used_at     timestamptz,
  ADD COLUMN ended_at          timestamptz,
  ADD COLUMN ended_by          uuid,
  ADD COLUMN end_reason        text,
  ADD COLUMN session_summary   jsonb,
  ADD COLUMN updated_at        timestamptz NOT NULL DEFAULT now();

ALTER TABLE saas.support_grant
  ADD CONSTRAINT support_grant_hours_ck CHECK (requested_hours IS NULL OR requested_hours BETWEEN 1 AND 72) NOT VALID,
  ADD CONSTRAINT support_grant_modules_ck
    CHECK (cardinality(modules) > 0 AND modules <@ ARRAY['core','ppl','att','pay','rec','saas']::text[]) NOT VALID,
  ADD CONSTRAINT support_grant_end_reason_ck
    CHECK (end_reason IS NULL OR end_reason IN ('EXPIRED','REVOKED_BY_TENANT','ENDED_BY_OPERATOR','WITHDRAWN'))
    NOT VALID;
ALTER TABLE saas.support_grant VALIDATE CONSTRAINT support_grant_hours_ck;
ALTER TABLE saas.support_grant VALIDATE CONSTRAINT support_grant_modules_ck;
ALTER TABLE saas.support_grant VALIDATE CONSTRAINT support_grant_end_reason_ck;

CREATE INDEX support_grant_open_ix ON saas.support_grant (valid_to) WHERE status IN ('APPROVED', 'ACTIVE');
CREATE INDEX support_grant_operator_ix ON saas.support_grant (operator_id, created_at);
CALL sys.attach_touch_trigger('saas.support_grant');

COMMENT ON COLUMN saas.support_grant.operator_id IS 'pii:P1 platform operator (operator realm subject, soft)';
COMMENT ON COLUMN saas.support_grant.ticket_ref IS 'pii:P1 support ticket reference';
COMMENT ON COLUMN saas.support_grant.reason IS 'pii:P1 why the operator needs access (shown to the tenant approver)';
COMMENT ON COLUMN saas.support_grant.operator_display IS 'pii:P1 operator name shown to the tenant (vendor staff)';
COMMENT ON COLUMN saas.support_grant.requested_hours IS 'pii:P0 requested duration; the window starts at approval (<= 72 h)';
COMMENT ON COLUMN saas.support_grant.workflow_instance_id IS 'pii:P0 -> core.workflow_instance (soft), saas.SUPPORT_GRANT';
COMMENT ON COLUMN saas.support_grant.decided_by IS 'pii:P1 tenant user who approved / rejected (core.user_account, soft)';
COMMENT ON COLUMN saas.support_grant.decided_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_grant.decision_note IS 'pii:P1 approver comment';
COMMENT ON COLUMN saas.support_grant.first_used_at IS 'pii:P0 first accepted request (APPROVED -> ACTIVE)';
COMMENT ON COLUMN saas.support_grant.ended_at IS 'pii:P0';
COMMENT ON COLUMN saas.support_grant.ended_by IS 'pii:P1 tenant user or operator who ended it; NULL = expiry';
COMMENT ON COLUMN saas.support_grant.end_reason IS 'pii:P0 EXPIRED | REVOKED_BY_TENANT | ENDED_BY_OPERATOR | WITHDRAWN';
COMMENT ON COLUMN saas.support_grant.session_summary IS 'pii:P0 counts of the session (requests, views, changes, exports); never values';
COMMENT ON COLUMN saas.support_grant.updated_at IS 'pii:P0';

-- --------------------------------------------------------------------------------------- master-data releases [P]
CREATE TABLE saas.master_data_release (
  id                 uuid        NOT NULL DEFAULT sys.uuid_v7(),
  release_no         bigint,                                   -- assigned at publish (monotonic, Core's release_no)
  title              text        NOT NULL,
  effective_date     date        NOT NULL,
  notice_vi          text,
  notice_en          text,
  content            jsonb       NOT NULL DEFAULT '{}'::jsonb,  -- countries, adminUnits, adminUnitMappings, banks, bankBranches
  status             text        NOT NULL DEFAULT 'DRAFT',
  created_by         uuid        NOT NULL,                     -- operator (soft)
  created_by_display text,
  created_at         timestamptz NOT NULL DEFAULT now(),
  submitted_at       timestamptz,
  reviewed_by        uuid,
  reviewed_at        timestamptz,
  review_note        text,
  published_by       uuid,
  published_at       timestamptz,
  content_sha256     text,
  item_counts        jsonb,
  last_error         text,
  last_attempt_at    timestamptz,
  updated_at         timestamptz NOT NULL DEFAULT now(),
  version            int         NOT NULL DEFAULT 0,
  CONSTRAINT master_data_release_pk PRIMARY KEY (id),
  CONSTRAINT master_data_release_no_uq UNIQUE (release_no),
  CONSTRAINT master_data_release_status_ck CHECK (status IN ('DRAFT','IN_REVIEW','APPROVED','PUBLISHED','WITHDRAWN')),
  CONSTRAINT master_data_release_four_eyes_ck CHECK (reviewed_by IS NULL OR reviewed_by <> created_by),
  CONSTRAINT master_data_release_published_ck CHECK (status <> 'PUBLISHED'
                                                     OR (release_no IS NOT NULL AND published_at IS NOT NULL))
);
CREATE INDEX master_data_release_status_ix ON saas.master_data_release (status, created_at);
CREATE TRIGGER trg_touch BEFORE UPDATE ON saas.master_data_release
  FOR EACH ROW EXECUTE FUNCTION sys.tg_touch_platform();
COMMENT ON TABLE saas.master_data_release IS
  '[P] Back-office releases of the global master data (BR-SAAS-032, US-SAAS-014/015); loaded into Core''s store.';
COMMENT ON COLUMN saas.master_data_release.id IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.release_no IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.title IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.effective_date IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.notice_vi IS 'pii:P0 change notice for tenants (vi)';
COMMENT ON COLUMN saas.master_data_release.notice_en IS 'pii:P0 change notice for tenants (en)';
COMMENT ON COLUMN saas.master_data_release.content IS 'pii:P0 public reference data only';
COMMENT ON COLUMN saas.master_data_release.status IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.created_by IS 'pii:P1 operator (soft)';
COMMENT ON COLUMN saas.master_data_release.created_by_display IS 'pii:P1 operator name';
COMMENT ON COLUMN saas.master_data_release.created_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.submitted_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.reviewed_by IS 'pii:P1 second operator (four eyes)';
COMMENT ON COLUMN saas.master_data_release.reviewed_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.review_note IS 'pii:P1';
COMMENT ON COLUMN saas.master_data_release.published_by IS 'pii:P1 operator (soft)';
COMMENT ON COLUMN saas.master_data_release.published_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.content_sha256 IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.item_counts IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.last_error IS 'pii:P0 last failed load (nothing was published)';
COMMENT ON COLUMN saas.master_data_release.last_attempt_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.updated_at IS 'pii:P0';
COMMENT ON COLUMN saas.master_data_release.version IS 'pii:P0';

GRANT SELECT, INSERT, UPDATE ON saas.master_data_release TO yhrm_platform;

-- ------------------------------------------------------------------------------------ platform audit hash chain
CREATE TABLE saas.platform_audit_chain_head (
  id          smallint    NOT NULL DEFAULT 1,
  last_seq    bigint      NOT NULL DEFAULT 0,
  last_hash   bytea       NOT NULL DEFAULT '\x'::bytea,
  updated_at  timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT platform_audit_chain_head_pk PRIMARY KEY (id),
  CONSTRAINT platform_audit_chain_head_one_ck CHECK (id = 1)
);
INSERT INTO saas.platform_audit_chain_head (id) VALUES (1) ON CONFLICT DO NOTHING;
COMMENT ON TABLE saas.platform_audit_chain_head IS '[P] Head of the platform audit hash chain (US-SAAS-020); sealer only.';
COMMENT ON COLUMN saas.platform_audit_chain_head.id IS 'pii:P0';
COMMENT ON COLUMN saas.platform_audit_chain_head.last_seq IS 'pii:P0';
COMMENT ON COLUMN saas.platform_audit_chain_head.last_hash IS 'pii:P0';
COMMENT ON COLUMN saas.platform_audit_chain_head.updated_at IS 'pii:P0';

CREATE UNIQUE INDEX platform_audit_event_seq_uq ON saas.platform_audit_event (chain_seq) WHERE chain_seq IS NOT NULL;
CREATE INDEX platform_audit_event_unsealed_ix ON saas.platform_audit_event (id) WHERE sealed_at IS NULL;
CREATE INDEX platform_audit_event_time_ix ON saas.platform_audit_event (occurred_at);

COMMENT ON COLUMN saas.platform_audit_event.actor_id IS 'pii:P1 operator (soft)';
COMMENT ON COLUMN saas.platform_audit_event.client_ip IS 'pii:P2 operator client IP';
COMMENT ON COLUMN saas.platform_audit_event.detail IS 'pii:P1 masked summary; never tenant business data';

CREATE OR REPLACE FUNCTION saas.platform_audit_canonical(e saas.platform_audit_event)
RETURNS text LANGUAGE sql STABLE AS $$
  SELECT jsonb_build_array(e.id, extract(epoch FROM e.occurred_at), e.actor_type, e.actor_id, e.tenant_id, e.action,
                           e.detail, host(e.client_ip))::text
$$;

-- Append-only: no DELETE ever (the platform audit is never purged), sealed rows are frozen, and only the seal
-- columns may change on an unsealed row (defence in depth on top of the grants).
CREATE OR REPLACE FUNCTION saas.tg_platform_audit_guard()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'platform audit events cannot be deleted' USING ERRCODE = '55000';
  END IF;
  IF OLD.sealed_at IS NOT NULL THEN
    RAISE EXCEPTION 'platform audit event % is sealed', OLD.id USING ERRCODE = '55000';
  END IF;
  IF (to_jsonb(NEW) - ARRAY['chain_seq','prev_hash','row_hash','sealed_at'])
     IS DISTINCT FROM (to_jsonb(OLD) - ARRAY['chain_seq','prev_hash','row_hash','sealed_at']) THEN
    RAISE EXCEPTION 'only seal columns may be updated on platform audit events' USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_platform_audit_guard BEFORE UPDATE OR DELETE ON saas.platform_audit_event
  FOR EACH ROW EXECUTE FUNCTION saas.tg_platform_audit_guard();

-- Seals pending events older than 2 s in id order (chain order = seal order). Run by yhrm_audit_sealer.
CREATE OR REPLACE FUNCTION saas.seal_platform_audit(p_limit int DEFAULT 5000)
RETURNS int LANGUAGE plpgsql AS $$
DECLARE
  h      saas.platform_audit_chain_head;
  r      saas.platform_audit_event;
  n      int := 0;
  v_hash bytea;
BEGIN
  SELECT * INTO h FROM saas.platform_audit_chain_head WHERE id = 1 FOR UPDATE;   -- one sealer at a time
  FOR r IN
    SELECT * FROM saas.platform_audit_event
     WHERE sealed_at IS NULL AND occurred_at < now() - interval '2 seconds'
     ORDER BY id
     LIMIT p_limit
     FOR UPDATE
  LOOP
    h.last_seq := h.last_seq + 1;
    v_hash := digest(h.last_hash || convert_to(saas.platform_audit_canonical(r), 'UTF8'), 'sha256');
    UPDATE saas.platform_audit_event
       SET chain_seq = h.last_seq, prev_hash = h.last_hash, row_hash = v_hash, sealed_at = now()
     WHERE id = r.id;
    h.last_hash := v_hash;
    n := n + 1;
  END LOOP;
  UPDATE saas.platform_audit_chain_head SET last_seq = h.last_seq, last_hash = h.last_hash, updated_at = now()
   WHERE id = 1;
  RETURN n;
END $$;

-- Returns the first broken sequence number in [p_from, p_to], or NULL when the chain is intact.
CREATE OR REPLACE FUNCTION saas.verify_platform_audit(p_from bigint, p_to bigint)
RETURNS bigint LANGUAGE plpgsql STABLE AS $$
DECLARE
  r saas.platform_audit_event;
  v_prev bytea;
  v_expected bigint := p_from;
BEGIN
  SELECT row_hash INTO v_prev FROM saas.platform_audit_event WHERE chain_seq = p_from - 1;
  v_prev := coalesce(v_prev, '\x'::bytea);
  FOR r IN SELECT * FROM saas.platform_audit_event WHERE chain_seq BETWEEN p_from AND p_to ORDER BY chain_seq
  LOOP
    IF r.chain_seq <> v_expected
       OR r.prev_hash IS DISTINCT FROM v_prev
       OR r.row_hash IS DISTINCT FROM digest(v_prev || convert_to(saas.platform_audit_canonical(r), 'UTF8'), 'sha256') THEN
      RETURN v_expected;
    END IF;
    v_prev := r.row_hash;
    v_expected := v_expected + 1;
  END LOOP;
  RETURN NULL;
END $$;

GRANT SELECT, UPDATE ON saas.platform_audit_chain_head TO yhrm_audit_sealer;
GRANT SELECT ON saas.platform_audit_chain_head TO yhrm_platform;
REVOKE EXECUTE ON FUNCTION saas.seal_platform_audit(int) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION saas.seal_platform_audit(int) TO yhrm_audit_sealer;
GRANT EXECUTE ON FUNCTION saas.platform_audit_canonical(saas.platform_audit_event) TO yhrm_audit_sealer, yhrm_platform;
GRANT EXECUTE ON FUNCTION saas.verify_platform_audit(bigint, bigint) TO yhrm_audit_sealer, yhrm_platform;
