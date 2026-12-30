-- rec (Dev3, round 3, D-rec-r2-dev3-01; R-07): the date a candidate went back on an accepted offer.
--
--   * rec.offer.reneged_at   set when the offer moves ACCEPTED -> RENEGED; NULL otherwise. Offers reneged before this
--                            column existed keep NULL, and R-07 falls back to responded_at for them (no backfill: the
--                            real reneging date is unknown).
--   * rec.tg_offer_guard     reneged_at may be written on a frozen (non-DRAFT) offer. This CREATE OR REPLACE starts
--                            from V202612241400 (integration, round 2) and keeps both of its parts: the allowed list
--                            with the portal evidence columns (Dev3, D-rec-dev3-02) and the anonymisation exception
--                            (Dev2, D-rec-int-05). Only reneged_at is added.
-- Expand only: one nullable column, one check, the guard's allowed list grows.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

ALTER TABLE rec.offer ADD COLUMN reneged_at timestamptz;
ALTER TABLE rec.offer
  ADD CONSTRAINT offer_reneged_at_ck CHECK (reneged_at IS NULL OR status = 'RENEGED') NOT VALID;
ALTER TABLE rec.offer VALIDATE CONSTRAINT offer_reneged_at_ck;
COMMENT ON COLUMN rec.offer.reneged_at IS
  'pii:P1 when the accepted offer became RENEGED (D-rec-r2-dev3-01); NULL for offers reneged before this column existed';

CREATE OR REPLACE FUNCTION rec.tg_offer_guard()
RETURNS trigger LANGUAGE plpgsql
AS $$
DECLARE
  allowed constant text[] := ARRAY['status','workflow_instance_id','approved_by','approved_at',
                                   'offer_letter_document_id','signed_document_id','esign_status',
                                   'sent_at','responded_at','decline_reason_code','response_comment',
                                   'response_channel','response_client_ip','response_portal_link_id',
                                   'reneged_at',
                                   'superseded_by','updated_at','updated_by','version'];
BEGIN
  IF TG_OP = 'DELETE' THEN
    IF OLD.status <> 'DRAFT' AND NOT sys.purge_bypass(OLD.tenant_id) THEN   -- D9
      RAISE EXCEPTION 'rec.offer %: only DRAFT offers may be deleted', OLD.id USING ERRCODE = '55000';
    END IF;
    RETURN OLD;
  END IF;
  IF OLD.status <> 'DRAFT' AND (to_jsonb(NEW) - allowed) IS DISTINCT FROM (to_jsonb(OLD) - allowed) THEN
    -- D-rec-int-05: anonymisation of the candidate may blank the justification text, nothing else
    IF NEW.out_of_band_justification = 'ANONYMISED'
       AND (to_jsonb(NEW) - allowed - 'out_of_band_justification'::text)
           IS NOT DISTINCT FROM (to_jsonb(OLD) - allowed - 'out_of_band_justification'::text)
       AND EXISTS (SELECT 1 FROM rec.application a
                     JOIN rec.candidate c ON c.tenant_id = a.tenant_id AND c.id = a.candidate_id
                    WHERE a.tenant_id = OLD.tenant_id AND a.id = OLD.application_id
                      AND c.status = 'ANONYMISED') THEN
      RETURN NEW;
    END IF;
    RAISE EXCEPTION 'rec.offer % (version %) is % and its terms are frozen; create offer_version + 1',
      OLD.id, OLD.offer_version, OLD.status USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END $$;
