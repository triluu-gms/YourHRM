-- =====================================================================================================================
-- mask_nonprod_hr.sql — masks the People schema (hr) of a NON-PRODUCTION copy (NFR-PPL-005, P2C Dev2).
--
-- NFR-PPL-005: identifiers, bank accounts, health, religion and ethnicity are encrypted per field AND masked in
-- non-production copies. Run this right after restoring a production backup into staging / UAT / dev, before anyone
-- connects. It is idempotent and runs in one transaction.
--
-- What it does (per tenant, or every tenant):
--   * P3 ciphertext (*_enc) is destroyed: nullable columns -> NULL, NOT NULL columns -> 1 byte that can never be
--     decrypted (the application treats it as a crypto-shredded value); blind indexes become a per-row digest (unique,
--     never equal to a real value's HMAC); *_last4 becomes '0000'.
--   * Special-status details (health, union / party membership) -> NULL.
--   * Names of persons, family members and emergency contacts -> pseudonyms; birth dates -> 1 January of the same
--     year (age-based rules keep working); personal phone / e-mail -> fixed test values; address lines -> a marker.
--   * Agreed salary amounts (P2, X-01) ARE masked by default (PPL-P2C-15, decision-log §21): scaled by a
--     per-employment factor 0.8..1.2 and rounded to the million. Only yhrm.mask_salary = 'off' keeps the real amounts,
--     for a performance-test or internal reconciliation copy approved by the data owner (the tenant); any other value
--     or no value masks them.
-- Who runs it (PPL-P2C-15): only the platform operations team (DBA), on a copy already detached from production, with
-- a change ticket naming the tenant, the target environment and the requester. It is not part of the application and
-- is never given to tenant users. It writes nothing to the tenant's audit chain (a copy is not a business change):
-- the evidence is the change ticket plus the final check below (no P3 left), kept in the operations ticket system.
-- Runbook: docs/05-deployment/runbooks/nonprod-copy-masking.md.
-- What it does NOT do: Core documents (scans, PDFs) and the other schemas; destroying the non-prod copy's subject
-- keys (saas.subject_key) is the SaaS script's job and makes every remaining ciphertext unreadable anyway.
--
-- Usage (as the schema owner / a superuser, never on production):
--   psql "$NONPROD_URL" -v ON_ERROR_STOP=1 \
--        -c "set yhrm.mask_confirm = 'NON-PROD-COPY'" \
--        [-c "set yhrm.mask_tenant_id = '<uuid>'"] [-c "set yhrm.mask_salary = 'off'"] \
--        -f database/postgresql/scripts/mask_nonprod_hr.sql
-- (with psql -c / -f in one call the settings stay in the session; mask_salary = 'off' only for an approved copy.)
-- =====================================================================================================================
BEGIN;

DO $$
BEGIN
  IF coalesce(current_setting('yhrm.mask_confirm', true), '') <> 'NON-PROD-COPY' THEN
    RAISE EXCEPTION 'Refused: set yhrm.mask_confirm = ''NON-PROD-COPY'' to confirm this is not production';
  END IF;
  IF current_database() ~* '(^|[_-])prod($|[_-])|production' THEN
    RAISE EXCEPTION 'Refused: database % looks like production', current_database();
  END IF;
END $$;

-- skip audit / touch / bi-temporal guard triggers: masking is not a business change (superuser or owner needed)
SET LOCAL session_replication_role = replica;

CREATE TEMP TABLE mask_scope ON COMMIT DROP AS
SELECT nullif(current_setting('yhrm.mask_tenant_id', true), '')::uuid AS tenant_id;

-- ---------------------------------------------------------------------------------------------------- persons
UPDATE hr.person p
   SET national_id_enc = NULL, national_id_bidx = NULL, national_id_last4 = CASE WHEN national_id_enc IS NULL THEN NULL ELSE '0000' END,
       tax_code_enc = NULL, tax_code_bidx = NULL, tax_code_last4 = CASE WHEN tax_code_enc IS NULL THEN NULL ELSE '0000' END,
       si_number_enc = NULL, si_number_bidx = NULL, si_number_last4 = CASE WHEN si_number_enc IS NULL THEN NULL ELSE '0000' END,
       hi_card_no_enc = NULL, ethnicity_enc = NULL, religion_enc = NULL,
       family_name = 'Nhân viên', middle_name = NULL,
       given_name = 'Mẫu ' || upper(substr(replace(p.id::text, '-', ''), 21, 12)),
       full_name = 'Nhân viên Mẫu ' || upper(substr(replace(p.id::text, '-', ''), 21, 12)),
       latin_name = NULL, preferred_name = NULL,
       birth_date = CASE WHEN birth_date IS NULL THEN NULL ELSE make_date(extract(year FROM birth_date)::int, 1, 1) END
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR p.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.person_identity_doc d
   SET doc_no_enc = '\x00'::bytea, doc_no_bidx = decode(md5('mask' || d.id::text), 'hex'), doc_no_last4 = '0000',
       issue_place = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR d.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.person_contact c
   SET contact_value = CASE WHEN contact_type ILIKE '%MAIL%' THEN 'masked+' || c.id || '@example.invalid'
                            ELSE '0900000000' END
 WHERE contact_type NOT LIKE 'WORK\_%'
   AND ((SELECT tenant_id FROM mask_scope) IS NULL OR c.tenant_id = (SELECT tenant_id FROM mask_scope));

UPDATE hr.person_address a
   SET address_line = CASE WHEN address_line IS NULL THEN NULL ELSE 'Địa chỉ đã che (non-prod)' END,
       legacy_address_text = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR a.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.emergency_contact e
   SET full_name = 'Người liên hệ mẫu', phone = '0900000000', alt_phone = NULL, email = NULL, address_text = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR e.tenant_id = (SELECT tenant_id FROM mask_scope);

-- ------------------------------------------------------------------------------------------ family and bank
UPDATE hr.family_member f
   SET national_id_enc = NULL, national_id_bidx = NULL, national_id_last4 = CASE WHEN national_id_enc IS NULL THEN NULL ELSE '0000' END,
       tax_code_enc = NULL, tax_code_bidx = NULL, tax_code_last4 = CASE WHEN tax_code_enc IS NULL THEN NULL ELSE '0000' END,
       full_name = 'Người thân ' || upper(substr(replace(f.id::text, '-', ''), 21, 12)),
       birth_date = CASE WHEN birth_date IS NULL THEN NULL ELSE make_date(extract(year FROM birth_date)::int, 1, 1) END
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR f.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.bank_account b
   SET account_no_enc = '\x00'::bytea, account_no_bidx = decode(md5('mask' || b.id::text), 'hex'),
       account_no_last4 = '0000', holder_name = 'CHU TAI KHOAN MAU'
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR b.tenant_id = (SELECT tenant_id FROM mask_scope);

-- --------------------------------------------------------------------------------------- sensitive details
UPDATE hr.special_status s SET detail_enc = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR s.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.personal_change_request r SET proposed_enc = '\x00'::bytea, previous_enc = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR r.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.preboarding_item i SET value_enc = NULL
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR i.tenant_id = (SELECT tenant_id FROM mask_scope);

UPDATE hr.hire_handoff h
   SET family_name = 'Ứng viên', middle_name = NULL, given_name = 'Mẫu', full_name = 'Ứng viên Mẫu',
       birth_date = CASE WHEN birth_date IS NULL THEN NULL ELSE make_date(extract(year FROM birth_date)::int, 1, 1) END
 WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR h.tenant_id = (SELECT tenant_id FROM mask_scope);

-- ------------------------------------------------------------------------------- salaries (on by default)
DO $$
BEGIN
  IF coalesce(current_setting('yhrm.mask_salary', true), '') = 'off' THEN
    RAISE NOTICE 'Salary amounts kept (yhrm.mask_salary = off): the change ticket must carry the data owner approval';
  ELSE
    UPDATE hr.salary_record s
       SET base_salary_amount = round(base_salary_amount * (0.8 + (('x' || substr(md5(s.employment_id::text), 1, 4))::bit(16)::int % 41) / 100.0), -6),
           agreed_net_amount = CASE WHEN agreed_net_amount IS NULL THEN NULL
                               ELSE round(agreed_net_amount * (0.8 + (('x' || substr(md5(s.employment_id::text), 1, 4))::bit(16)::int % 41) / 100.0), -6) END
     WHERE (SELECT tenant_id FROM mask_scope) IS NULL OR s.tenant_id = (SELECT tenant_id FROM mask_scope);
  END IF;
END $$;

-- ------------------------------------------------------------------------------------------------- check
DO $$
DECLARE left_over bigint;
BEGIN
  SELECT count(*) INTO left_over FROM hr.person p
   WHERE (national_id_enc IS NOT NULL OR tax_code_enc IS NOT NULL OR si_number_enc IS NOT NULL
          OR hi_card_no_enc IS NOT NULL OR religion_enc IS NOT NULL OR ethnicity_enc IS NOT NULL)
     AND ((SELECT tenant_id FROM mask_scope) IS NULL OR p.tenant_id = (SELECT tenant_id FROM mask_scope));
  IF left_over > 0 THEN
    RAISE EXCEPTION 'Masking incomplete: % persons still hold P3 ciphertext', left_over;
  END IF;
  RAISE NOTICE 'hr masked for %', coalesce((SELECT tenant_id::text FROM mask_scope), 'every tenant');
END $$;

COMMIT;
