package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.ReorgMappings.Failure;
import vn.yourhrm.core.internal.infra.CoreInbox;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Bus consumers of the organisation / position slice (Dev1 core-p2). Payloads are parsed here into Core's own values
 * (Core may not depend on Recruitment or People); deduped through {@code core.inbox_message}; a failure is thrown so
 * the bus retries it.
 */
final class OrgPositionBusConsumers {

    private OrgPositionBusConsumers() {
    }

    static UUID uuid(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() || n.asString().isBlank() ? null : UUID.fromString(n.asString());
    }

    static String text(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }

    static int integer(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() ? 0 : n.asInt();
    }

    static LocalDate date(JsonNode p, String field) {
        JsonNode n = p.get(field);
        return n == null || n.isNull() || n.asString().isBlank() ? null : LocalDate.parse(n.asString());
    }

    /**
     * {@code core.RecruitmentRequisitions} (C-17, BR-CORE-024): {@code rec.RequisitionStatusChanged} keeps the
     * projection {@code core.ext_rec_requisition} (one row per requisition, last state wins) behind the "in
     * recruitment" figure of the position occupancy and the reorg impact analysis.
     */
    @Component
    static class RequisitionConsumer implements BusConsumer {

        static final String NAME = "core.RecruitmentRequisitions";
        static final String REQUISITION_STATUS_CHANGED = "rec.RequisitionStatusChanged";

        private final CoreInbox inbox;
        private final JdbcClient jdbc;
        private final JsonMapper json;

        RequisitionConsumer(CoreInbox inbox, JdbcClient jdbc, JsonMapper json) {
            this.inbox = inbox;
            this.jdbc = jdbc;
            this.json = json;
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public Set<String> eventTypes() {
            return Set.of(REQUISITION_STATUS_CHANGED);
        }

        @Override
        @Transactional
        public void handle(BusEvent event) {
            JsonNode p = json.readTree(event.payload());
            inbox.handle(NAME, event.eventId(), event.eventType(), () -> {
                UUID requisition = uuid(p, "requisitionId");
                if (requisition == null) {
                    return false;
                }
                jdbc.sql("""
                                insert into core.ext_rec_requisition (tenant_id, requisition_id, code, legal_entity_id,
                                       org_unit_id, position_id, status, vacancies, filled_count, reserved_count,
                                       open_vacancies, effective_date, last_event_id)
                                values (:t, :id, :code, :le, :ou, :pos, :status, :vac, :filled, :reserved, :open, :eff, :ev)
                                on conflict (tenant_id, requisition_id) do update
                                   set code = excluded.code, legal_entity_id = excluded.legal_entity_id,
                                       org_unit_id = excluded.org_unit_id, position_id = excluded.position_id,
                                       status = excluded.status, vacancies = excluded.vacancies,
                                       filled_count = excluded.filled_count, reserved_count = excluded.reserved_count,
                                       open_vacancies = excluded.open_vacancies, effective_date = excluded.effective_date,
                                       last_event_id = excluded.last_event_id, updated_at = now()""")
                        .param("t", TenantContext.current().tenantId()).param("id", requisition)
                        .param("code", text(p, "code") == null ? requisition.toString() : text(p, "code"))
                        .param("le", uuid(p, "legalEntityId")).param("ou", uuid(p, "orgUnitId"))
                        .param("pos", uuid(p, "positionId"))
                        .param("status", text(p, "status") == null ? "UNKNOWN" : text(p, "status"))
                        .param("vac", integer(p, "vacancies")).param("filled", integer(p, "filledCount"))
                        .param("reserved", integer(p, "reservedCount"))
                        .param("open", Math.max(0, integer(p, "openVacancies")))
                        .param("eff", date(p, "effectiveDate")).param("ev", event.eventId())
                        .update();
                return true;
            });
        }
    }

    /**
     * {@code core.StaffingPlanHeadcount} (C-25, CORE-P2-08): {@code rec.StaffingPlanApproved} becomes a headcount
     * change proposal ({@link HeadcountProposalService#receive}); nothing is applied automatically. Replays are
     * no-ops (inbox, and one proposal per plan version).
     */
    @Component
    static class StaffingPlanConsumer implements BusConsumer {

        static final String NAME = "core.StaffingPlanHeadcount";
        static final String STAFFING_PLAN_APPROVED = "rec.StaffingPlanApproved";

        private final CoreInbox inbox;
        private final HeadcountProposalService proposals;
        private final JsonMapper json;

        StaffingPlanConsumer(CoreInbox inbox, HeadcountProposalService proposals, JsonMapper json) {
            this.inbox = inbox;
            this.proposals = proposals;
            this.json = json;
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public Set<String> eventTypes() {
            return Set.of(STAFFING_PLAN_APPROVED);
        }

        @Override
        @Transactional
        public void handle(BusEvent event) {
            JsonNode p = json.readTree(event.payload());
            inbox.handle(NAME, event.eventId(), event.eventType(), () -> {
                UUID plan = uuid(p, "planId");
                UUID le = uuid(p, "legalEntityId");
                LocalDate start = date(p, "periodStart");
                if (plan == null || le == null || start == null) {
                    return false;
                }
                List<HeadcountProposalService.PlanLine> lines = new ArrayList<>();
                JsonNode list = p.get("lines");
                if (list != null && list.isArray()) {
                    for (JsonNode l : list) {
                        JsonNode fte = l.get("plannedFte");
                        lines.add(new HeadcountProposalService.PlanLine(uuid(l, "lineId"), uuid(l, "orgUnitId"),
                                uuid(l, "positionId"), text(l, "proposedPositionRef"), uuid(l, "jobTitleId"),
                                uuid(l, "gradeId"), integer(l, "plannedHc"),
                                fte == null || fte.isNull() ? null : new java.math.BigDecimal(fte.asString())));
                    }
                }
                return proposals.receive(new HeadcountProposalService.PlanApproved(event.eventId(), plan, le,
                        text(p, "planCode"), integer(p, "planVersion"), uuid(p, "supersededPlanId"), start,
                        date(p, "periodEnd"), lines));
            });
        }
    }

    /**
     * {@code core.ReorgMapping} (BR-CORE-014, GAP-053): {@code people.ReorgMappingCompleted {packageId, batchId, moved,
     * failed | failures[]}} completes an activated package (ACTIVE or ACTIVATED_WITH_ERRORS); a later one for the same
     * package (People re-ran its batch after fixes, CORE-P2-40) updates the mappings and turns the package ACTIVE once
     * no failure remains. Deduplicated per event id by the inbox; a repeated report with the same content changes
     * nothing.
     */
    @Component
    static class ReorgMappingConsumer implements BusConsumer {

        static final String NAME = "core.ReorgMapping";
        static final String MAPPING_COMPLETED = "people.ReorgMappingCompleted";

        private final CoreInbox inbox;
        private final ReorgService reorgs;
        private final JsonMapper json;

        ReorgMappingConsumer(CoreInbox inbox, ReorgService reorgs, JsonMapper json) {
            this.inbox = inbox;
            this.reorgs = reorgs;
            this.json = json;
        }

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public Set<String> eventTypes() {
            return Set.of(MAPPING_COMPLETED);
        }

        @Override
        @Transactional
        public void handle(BusEvent event) {
            JsonNode p = json.readTree(event.payload());
            inbox.handle(NAME, event.eventId(), event.eventType(), () -> {
                UUID packageId = uuid(p, "packageId");
                if (packageId == null) {
                    return false;
                }
                List<Failure> failures = new ArrayList<>();
                JsonNode list = p.get("failures");
                if (list != null && list.isArray()) {
                    for (JsonNode f : list) {
                        // People sends errorCode (people.ReorgMappingCompleted v1); "error" is the older name
                        String error = text(f, "errorCode");
                        failures.add(new Failure(uuid(f, "employmentId"), error != null ? error : text(f, "error")));
                    }
                } else {
                    for (int i = 0; i < integer(p, "failed"); i++) {
                        failures.add(new Failure(null, null));
                    }
                }
                reorgs.mappingCompleted(packageId, integer(p, "moved"), failures, uuid(p, "batchId"),
                        event.eventId());
                return true;
            });
        }
    }
}
