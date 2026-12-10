package vn.yourhrm.shared.common.bus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A domain event as delivered by the Phase-1 event bus (ADR-0004 rev. 2, architecture-overview §7.2): the envelope
 * columns of the producer's {@code <schema>.outbox_event} plus the JSON payload. Consumers parse the payload into
 * their own DTO, never the producer's classes, so a module can consume events of a module it may not depend on.
 *
 * @param tenantId    the tenant; the sentinel tenant for platform-wide events (see {@link #global()})
 * @param initialLoad produced by the go-live opening-balance import (ADR-0037): skip side effects
 * @param payload     the event as JSON (minimised, D7)
 */
public record BusEvent(UUID eventId, String eventType, int schemaVersion, String sourceSchema, UUID tenantId,
        UUID legalEntityId, String aggregateType, UUID aggregateId, Instant occurredAt, LocalDate effectiveDate,
        String correlationId, boolean initialLoad, boolean global, String payload) {
}
