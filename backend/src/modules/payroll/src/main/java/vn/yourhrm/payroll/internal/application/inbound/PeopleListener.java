package vn.yourhrm.payroll.internal.application.inbound;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.Hire;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.Participation;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.SalaryVersion;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.AssignmentEvents.TemporaryTransferChanged;
import vn.yourhrm.people.api.EmploymentEvents.PrimaryEmploymentChanged;
import vn.yourhrm.people.api.FamilyEvents;
import vn.yourhrm.people.api.FamilyEvents.DependantChanged;
import vn.yourhrm.people.api.PeopleEvent;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.people.api.PersonEvents.SpecialStatusChanged;
import vn.yourhrm.people.api.SalaryEvents.Allowance;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.api.SeparationEvents.TerminationCancelled;

/**
 * Payroll's consumer of People's in-process events after People's commit (US-PAY-022, IF-PAY-C-07..16), each through
 * Payroll's inbox ({@code pay.inbox_message}: dedupe, FAILED dead letter). It keeps the read-only copies the engine
 * reads ({@code employee_pay_profile}, {@code ext_hr_salary}, {@code ext_hr_dependant_claim},
 * {@code ext_hr_insurance_participation}); People stays the owner:
 * <ul>
 * <li>{@code EmployeeHired} (preview = PRE_HIRE), {@code HireCancelled}, {@code EmployeeTerminated},
 * {@code TerminationCancelled}: the profile and its status / end date;</li>
 * <li>{@code ContractChanged}: the current contract type; {@code PersonalDataChanged}: tax residency and stays in Vietnam;
 * {@code PrimaryEmploymentChanged}: the dated purposes ({@code PIT_FAMILY_DEDUCTION});</li>
 * <li>{@code SalaryChanged}: one {@code ext_hr_salary} row per salary-record version; a CORRECTION supersedes the
 * version it replaces (kept for as-known reads), a CHANGE closes the previous version;</li>
 * <li>{@code DependantChanged}: the claim months of the claiming employment; {@code InsuranceParticipationChanged}:
 * per type, a CANCELLED row is removed.</li>
 * </ul>
 * In-process events carry no envelope id: the inbox key is a content id, so a redelivered identical event is a
 * DUPLICATE.
 */
@Component
class PeopleListener {

    static final String CONSUMER = "pay.PeopleProjection";
    private static final Set<String> INSURANCE_TYPES = Set.of("SI", "HI", "UI", "OA_OD");

    private final Inbound inbound;
    private final ProjectionStore store;
    private final vn.yourhrm.payroll.internal.infra.netscope.NetScopeStore netScopes;

    PeopleListener(Inbound inbound, ProjectionStore store,
            vn.yourhrm.payroll.internal.infra.netscope.NetScopeStore netScopes) {
        this.inbound = inbound;
        this.store = store;
        this.netScopes = netScopes;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeHired e) {
        receive(e, id -> {
            store.upsertHire(new Hire(e.employmentId(), e.personId(), e.legalEntityId(), e.orgUnitId(),
                    e.employeeNo(), e.fullName(), e.preview() ? "PRE_HIRE" : "ACTIVE", e.hireDate(),
                    e.workerCategoryCode(), e.employeeCategoryCode(), e.locationId()), id);
            return true;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(HireCancelled e) {
        receive(e, id -> store.setStatus(e.employmentId(), "CANCELLED", null, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeTerminated e) {
        receive(e, id -> store.setStatus(e.employmentId(), "TERMINATED", e.terminationDate(), id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationCancelled e) {
        receive(e, id -> e.employmentReinstated() && store.setStatus(e.employmentId(), "ACTIVE", null, id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(ContractChanged e) {
        receive(e, id -> {
            boolean applied = false;
            // US-PAY-053: suspensions stop the pay and the SI of their days
            if ("SUSPENDED".equals(e.subtype())) {
                java.util.UUID source = e.suspensionId() != null ? e.suspensionId() : id;
                store.upsertInterruption(new ProjectionStore.Interruption(source, e.employmentId(), "SUSPENSION",
                        e.effectiveDate(), e.suspendedUntil(), null, null, false), e.suspensionReasonCode(), id);
                applied = true;
            } else if ("RESUMED".equals(e.subtype())) {
                applied = store.endInterruption(e.suspensionId(), e.employmentId(), "SUSPENSION",
                        e.effectiveDate().minusDays(1), id) != null;
            }
            if (e.contractTypeCode() != null) {
                applied |= store.setContract(e.employmentId(), e.contractTypeCode(), e.startDate(), e.endDate(), id);
            }
            return applied;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TemporaryTransferChanged e) {
        receive(e, id -> switch (e.status()) {
            case "STARTED" -> {
                var w = e.wageProtection();
                store.upsertInterruption(new ProjectionStore.Interruption(e.assignmentId(), e.employmentId(),
                        "TEMP_TRANSFER", e.startDate(), e.endDate(), w == null ? null : w.previousWageWorkingDays(),
                        w == null ? null : w.newWageMinPctOfPrevious(), w != null && w.notBelowRegionalMinimum()),
                        null, id);
                yield true;
            }
            case "ENDED" -> store.endInterruption(e.assignmentId(), e.employmentId(), "TEMP_TRANSFER",
                    e.effectiveDate().minusDays(1), id) != null;
            case "CANCELLED" -> store.deleteInterruption(e.assignmentId());
            default -> false;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PersonalDataChanged e) {
        receive(e, id -> {
            boolean applied = false;
            if (e.presencePeriod() != null && e.presencePeriod().presencePeriodId() != null
                    && e.presencePeriod().entryDate() != null) {
                store.upsertPresence(e.presencePeriod().presencePeriodId(), e.personId(),
                        e.presencePeriod().entryDate(), e.presencePeriod().exitDate(), id);
                applied = true;
            }
            if (e.taxResidency() != null && e.taxResidency().status() != null) {
                applied |= store.setResidency(e.personId(), e.taxResidency().status(), e.taxResidency().validFrom(),
                        id) > 0;
            }
            return applied;
        });
    }

    /**
     * Union membership (UNION_MEMBER special status, IF-PAY-C-16): an open-ended status makes the person a member; a
     * cancelled one, or one given an end date, ends the dues (the projection keeps the current state only).
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(SpecialStatusChanged e) {
        receive(e, id -> {
            if (!"UNION_MEMBER".equals(e.statusType())) {
                return false;
            }
            // CREATED / CHANGED open-ended = member; CANCELLED or an end date = no longer paying dues
            boolean ended = "CANCELLED".equals(e.change()) || e.validTo() != null;
            return store.setUnionMember(e.personId(), !ended, e.validFrom(), id) > 0;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PrimaryEmploymentChanged e) {
        receive(e, id -> {
            boolean applied = store.setPrimaryPurpose(e.employmentId(), e.purpose(), e.validFrom(), e.validTo(), id);
            if (e.previousEmploymentId() != null && !e.previousEmploymentId().equals(e.employmentId())) {
                // the previous primary employment loses the purpose from the new one's start
                applied |= store.setPrimaryPurpose(e.previousEmploymentId(), e.purpose(), e.validFrom(),
                        e.validFrom(), id);
            }
            return applied;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(SalaryChanged e) {
        receive(e, id -> {
            if (e.supersededRecordId() != null && !e.supersededRecordId().equals(e.salaryRecordId())) {
                if ("CORRECTION".equals(e.changeKind())) {
                    store.supersedeSalary(e.supersededRecordId());
                } else {
                    store.closeSalary(e.supersededRecordId(), e.validFrom());
                }
            }
            store.upsertSalary(new SalaryVersion(e.salaryRecordId(), e.employmentId(), e.payBasis(),
                    e.salaryKind() == null ? "MONTHLY" : e.salaryKind(), e.baseSalaryAmount(),
                    e.agreedNetAmount(), e.siSalaryAmount(), e.currencyCode(), e.payScaleCode(),
                    e.payScaleStepCode(), e.probationPct(), allowances(e.allowances()), e.validFrom(),
                    e.validTo()), id);
            store.setPayBasis(e.employmentId(), e.payBasis());
            netScopes.setEmployeeScope(e.salaryRecordId(), e.netGuaranteedScope()); // BR-PAY-021 (Dev1 pay-p2)
            return true;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(DependantChanged e) {
        receive(e, id -> {
            if (FamilyEvents.TRANSFERRED.equals(e.subtype()) && e.previousDependantId() != null) {
                store.endDependantClaim(e.previousDependantId(), e.fromMonth().minusMonths(1));
            }
            store.upsertDependantClaim(e.dependantId(), e.employmentId(), e.personId(), e.fromMonth(), e.toMonth(),
                    e.reasonCode(), e.relationshipCode(), id);
            return true;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(InsuranceParticipationChanged e) {
        receive(e, id -> {
            if (!INSURANCE_TYPES.contains(e.insuranceType())) {
                return false;
            }
            if ("CANCELLED".equals(e.status())) {
                store.deleteParticipation(e.participationId());
                return true;
            }
            String status = e.participating() ? "PARTICIPATING"
                    : e.exemptionReasonCode() != null ? "EXEMPT" : "NOT_ELIGIBLE";
            store.upsertParticipation(new Participation(e.participationId(), e.employmentId(), e.personId(),
                    e.insuranceType(), status, e.exemptionReasonCode(), e.validFrom(), e.validTo(), basisRule(e.basisRule())),
                    id);
            return true;
        });
    }

    /** US-PAY-062: People's multi-contract basis rule; an unknown value is not stored. */
    static String basisRule(String rule) {
        return rule != null && BASIS_RULES.contains(rule) ? rule : null;
    }

    private static final java.util.Set<String> BASIS_RULES = java.util.Set.of("FIRST_CONTRACT", "HIGHEST_SALARY",
            "EACH_EMPLOYER");

    private static List<Map<String, Object>> allowances(List<Allowance> list) {
        if (list == null) {
            return List.of();
        }
        return list.stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("component_code", a.componentCode());
            m.put("amount", a.amount() == null ? BigDecimal.ZERO : a.amount());
            m.put("is_in_si_salary", a.inSiSalary());
            return m;
        }).toList();
    }

    private void receive(PeopleEvent e, Inbound.Handler handler) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, handler);
    }
}
