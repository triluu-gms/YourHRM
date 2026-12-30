/**
 * Recruitment module (BRD 05-recruitment, schema {@code rec}, Phase 2): staffing plans, requisitions, job openings and
 * postings, candidates and applications, pipeline, interviews and assessments, offers, pre-boarding, the
 * {@code rec.CandidateHired} hand-off to People, referrals and candidate privacy. Connects with its own pool and login
 * role {@code yhrm_app_rec} (ADR-0021). Only {@code vn.yourhrm.recruitment.api} is visible to other modules.
 */
@ApplicationModule(displayName = "Recruitment")
package vn.yourhrm.recruitment;

import org.springframework.modulith.ApplicationModule;
