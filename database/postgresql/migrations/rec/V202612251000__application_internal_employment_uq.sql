-- Recruitment Phase 2 round 3 (Dev1, D-rec-r2-dev1-02): an internal application (internal job board) is identified by
-- the applicant's employment, not by an e-mail. One application per employment and opening; the index also serves the
-- intake's look-up of the employee's earlier internal applications (re-use of their candidate profile).
--
-- Before this round every internal application created a new candidate and application, so a database that already
-- holds internal applications may hold two for the same employment and opening. The migration must not fail there:
-- with such rows the index is created non-unique (same name, same columns) and a WARNING names the count; the
-- application check in PipelineCareerIntake still answers 409. Clean the rows up and re-run the DO block below to get
-- the unique index (D-rec-r3-dev1-01). rec.application is tenant-scoped under RLS; tenant_id leads the index like every
-- other tenant index, and the index itself needs no policy.
SET lock_timeout = '3s';
SET statement_timeout = '60s';

DO $$
DECLARE
    dup integer;
BEGIN
    SELECT count(*) INTO dup
      FROM (SELECT 1
              FROM rec.application
             WHERE internal_employment_id IS NOT NULL
             GROUP BY tenant_id, internal_employment_id, job_opening_id
            HAVING count(*) > 1) d;
    IF dup = 0 THEN
        CREATE UNIQUE INDEX application_internal_employment_uq
            ON rec.application (tenant_id, internal_employment_id, job_opening_id)
         WHERE internal_employment_id IS NOT NULL;
    ELSE
        RAISE WARNING 'rec.application: % employment x opening pairs have more than one internal application; '
                      'application_internal_employment_uq is created non-unique (D-rec-r3-dev1-01)', dup;
        CREATE INDEX application_internal_employment_uq
            ON rec.application (tenant_id, internal_employment_id, job_opening_id)
         WHERE internal_employment_id IS NOT NULL;
    END IF;
END $$;
