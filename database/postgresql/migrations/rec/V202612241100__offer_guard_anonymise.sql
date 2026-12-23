-- rec (Dev2, round 2, D-rec-int-05): candidate anonymisation also blanks the free text of offers.
-- rec.tg_offer_guard freezes every non-life-cycle column once an offer leaves DRAFT (BR-REC-046), which includes
-- out_of_band_justification (free text that often names the candidate's circumstances). response_comment is already
-- a life-cycle column. Narrow exception, nothing else is relaxed:
--   * only out_of_band_justification may change,
--   * only to the marker 'ANONYMISED' (offer_oob_ck needs a non-null justification on an out-of-band offer),
--   * only when the candidate of the offer's application is already ANONYMISED (CandidatePrivacyService.anonymise
--     anonymises rec.candidate first, in the same transaction).
-- Amounts, terms and the simulation stamp stay frozen.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CREATE OR REPLACE FUNCTION rec.tg_offer_guard()
RETURNS trigger LANGUAGE plpgsql
AS $$
DECLARE
  allowed constant text[] := ARRAY['status','workflow_instance_id','approved_by','approved_at',
                                   'offer_letter_document_id','signed_document_id','esign_status',
                                   'sent_at','responded_at','decline_reason_code','response_comment',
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

COMMENT ON COLUMN rec.offer.out_of_band_justification IS
  'pii:P2 free text; set to the marker ANONYMISED when the candidate is anonymised (D-rec-int-05)';
COMMENT ON COLUMN rec.offer.response_comment IS 'pii:P2 candidate''s message; nulled on candidate anonymisation';
COMMENT ON COLUMN rec.scorecard.ratings IS
  'pii:P2 [{"criterion","rating","note"}]; the free-text note is removed on candidate anonymisation, ratings stay';
COMMENT ON COLUMN rec.assessment.invite_url IS 'pii:P2 candidate-specific link; nulled on candidate anonymisation';
COMMENT ON COLUMN rec.assessment.external_ref IS 'pii:P2 vendor reference of the attempt; nulled on candidate anonymisation';
COMMENT ON COLUMN rec.interview.location_text IS 'pii:P1 interview place / dial-in text; nulled on candidate anonymisation';
COMMENT ON COLUMN rec.interview.meeting_url IS 'pii:P1 meeting link; nulled on candidate anonymisation';
