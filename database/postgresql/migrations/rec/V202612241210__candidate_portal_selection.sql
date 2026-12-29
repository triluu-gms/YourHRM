-- rec (Dev3, round 2, D-rec-dev3-02; BR-REC-034/045/046): the candidate picks an interview slot and answers an offer
-- through the candidate portal (magic link, C25 stand-in, D-rec-dev4-02) instead of a recruiter recording it.
--
--   * rec.candidate_portal_token.purpose   + INTERVIEW (slot choice) and OFFER (offer answer); both are bound to one
--                                          application, like PREBOARDING.
--   * rec.offer.response_channel           PORTAL (the candidate answered through the portal) or RECRUITER (recorded
--                                          with rec.offer.respond, e.g. an answer by phone); NULL before an answer.
--   * rec.offer.response_client_ip         client address of the answer (acceptance evidence).
--   * rec.offer.response_portal_link_id    the portal link (rec.candidate_portal_token.id) the answer came through.
--   * rec.tg_offer_guard                   the three evidence columns may be written on a frozen (non-DRAFT) offer,
--                                          like responded_at.
-- Expand only: wider checks, nullable columns, the guard's allowed list grows.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.candidate_portal_token DROP CONSTRAINT candidate_portal_token_purpose_ck;
ALTER TABLE rec.candidate_portal_token
  ADD CONSTRAINT candidate_portal_token_purpose_ck CHECK (purpose IN ('PREBOARDING','PRIVACY','INTERVIEW','OFFER'));
ALTER TABLE rec.candidate_portal_token DROP CONSTRAINT candidate_portal_token_app_ck;
ALTER TABLE rec.candidate_portal_token
  ADD CONSTRAINT candidate_portal_token_app_ck
    CHECK (purpose NOT IN ('PREBOARDING','INTERVIEW','OFFER') OR application_id IS NOT NULL);

ALTER TABLE rec.offer
  ADD COLUMN response_channel        text,
  ADD COLUMN response_client_ip      text,
  ADD COLUMN response_portal_link_id uuid;
ALTER TABLE rec.offer
  ADD CONSTRAINT offer_response_channel_ck CHECK (response_channel IN ('PORTAL','RECRUITER')) NOT VALID,
  ADD CONSTRAINT offer_response_ip_ck CHECK (length(response_client_ip) <= 64) NOT VALID,
  ADD CONSTRAINT offer_response_link_ck CHECK (response_channel = 'PORTAL' OR response_portal_link_id IS NULL) NOT VALID;
ALTER TABLE rec.offer VALIDATE CONSTRAINT offer_response_channel_ck;
ALTER TABLE rec.offer VALIDATE CONSTRAINT offer_response_ip_ck;
ALTER TABLE rec.offer VALIDATE CONSTRAINT offer_response_link_ck;
COMMENT ON COLUMN rec.offer.response_channel IS
  'pii:P1 PORTAL = the candidate answered through the candidate portal; RECRUITER = recorded by a recruiter (D-rec-dev3-02)';
COMMENT ON COLUMN rec.offer.response_client_ip IS
  'pii:P2 client address of the answer (acceptance evidence, D-rec-dev3-02); nulled on anonymisation';
COMMENT ON COLUMN rec.offer.response_portal_link_id IS
  'pii:P1 rec.candidate_portal_token.id of the portal link the candidate answered through (soft reference)';

CREATE OR REPLACE FUNCTION rec.tg_offer_guard()
RETURNS trigger LANGUAGE plpgsql
AS $$
DECLARE
  allowed constant text[] := ARRAY['status','workflow_instance_id','approved_by','approved_at',
                                   'offer_letter_document_id','signed_document_id','esign_status',
                                   'sent_at','responded_at','decline_reason_code','response_comment',
                                   'response_channel','response_client_ip','response_portal_link_id',
                                   'superseded_by','updated_at','updated_by','version'];
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' AND NOT sys.purge_bypass(OLD.tenant_id) THEN   -- D9
      RAISE EXCEPTION 'rec.offer %: only DRAFT offers may be deleted', OLD.id USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (to_jsonb(NEW) - allowed) IS DISTINCT FROM (to_jsonb(OLD) - allowed) THEN
    RAISE EXCEPTION 'rec.offer % (version %) is % and its terms are frozen; create offer_version + 1',
      OLD.id, OLD.offer_version, OLD.status USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
