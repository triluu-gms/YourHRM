package vn.yourhrm.saas.internal.domain.legal;

import java.time.Instant;
import java.util.UUID;

/**
 * A legal parameter pack ({@code saas.legal_param_pack}): a cumulative snapshot of every statutory parameter with its
 * full effective history, immutable once PUBLISHED (ADR-0025). The latest PUBLISHED pack is current for every date.
 *
 * @param legalReferences JSON array of the legal documents the pack implements
 */
public record LegalPack(UUID id, String packCode, long version, String title, String status, String legalReferences,
        Instant publishedAt) {

    /** The pack code of the Vietnamese statutory packs (the only one in Phase 1). */
    public static final String VN = "VN";
}
