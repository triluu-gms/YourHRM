package vn.yourhrm.people.internal.application.documents;

import java.time.LocalDate;
import java.util.UUID;

/**
 * People's view of Core's document retention (BR-CORE-104). PPL-INTEGRATE: Dev4 core-p2 — Core's
 * {@code vn.yourhrm.core.api.DocumentRetention#anchorSubject(UUID, String, LocalDate)} (branch
 * {@code dev4/core-p2-audit-retention}, not merged): once integrated, an adapter bean delegating to it makes Core purge
 * the stored files from the same anchor (employment end). Without a bean People only keeps its own repository rows.
 */
public interface CoreDocumentRetention {

    /** Sets the retention anchor of the person's Core documents of {@code retentionClass}; returns rows changed. */
    int anchorSubject(UUID subjectPersonId, String retentionClass, LocalDate anchorDate);
}
