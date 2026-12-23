-- rec (integration, round 2): rec.tg_offer_guard was redefined by two branches.
--   * V202612241100 (Dev2, D-rec-int-05): anonymisation may set out_of_band_justification to 'ANONYMISED'.
--   * V202612241210 (Dev3, D-rec-dev3-02): the portal answer evidence columns may be written on a frozen offer.
-- Flyway runs 1210 after 1100, so 1210 dropped Dev2's exception. This version keeps both: the allowed list of
-- 1210 and the anonymisation exception of 1100. response_client_ip is in the allowed list, so anonymisation may
-- null it (D-rec-r2-dev3-03).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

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
