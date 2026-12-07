package vn.yourhrm.payroll.internal.application.gl;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.SystemComponentNames;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.Journal;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;
import vn.yourhrm.payroll.internal.domain.gl.GlMapping;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.gl.GlMappingStore;
import vn.yourhrm.payroll.internal.infra.gl.GlMappingStore.ComponentRef;
import vn.yourhrm.payroll.internal.infra.gl.GlMappingStore.MappingRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * GL mapping per legal entity (US-PAY-101, BR-PAY-113): every pay component that posts (earnings, allowances,
 * deductions, insurance, PIT) gets a debit and a credit account per legal entity, or tenant-wide, per cost category,
 * effective-dated; a component without one is an exception ({@link #unmapped}) and blocks the GL export.
 *
 * <p>Kernel lines (BASE_SALARY, SI_EE, PIT, NET_PAY ...) have no tenant component until they are mapped: mapping one
 * creates its engine-owned ({@code is_system}) component (P13-04). Scope: a legal entity's mappings need
 * {@code pay.gl.*} on that legal entity (hidden = 404), tenant-wide ones need the permission tenant-wide.
 *
 * <p>{@link #buildJournal} is the API the GL export of an approved run (US-PAY-102) calls with the run's result lines;
 * it authorises nothing (the run export does).
 */
@Service
public class GlMappingService {

    /** Kernel codes and the component type of their engine-owned component. */
    static final Map<String, String> KERNEL_TYPES = kernelTypes();

    /** Kernel codes that post and must therefore be mapped. */
    static final Set<String> KERNEL_MUST_MAP = Set.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY,
            KernelCodes.OT_PAY, KernelCodes.NIGHT_PAY, KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE,
            KernelCodes.SI_ER, KernelCodes.HI_ER, KernelCodes.UI_ER, KernelCodes.OA_OD_ER, KernelCodes.TU_EE,
            KernelCodes.TU_ER, KernelCodes.PIT);

    public record MappingView(UUID id, UUID legalEntityId, String componentCode, String costCategory,
            String chartOfAccounts, String debitAccount, String creditAccount, Map<String, String> segmentRules,
            LocalDate validFrom, LocalDate validTo, int version) {
    }

    /** A mapping as entered; on update, the component and the legal entity cannot change. */
    public record MappingInput(UUID legalEntityId, String componentCode, String costCategory, String chartOfAccounts,
            String debitAccount, String creditAccount, Map<String, String> segmentRules, LocalDate validFrom,
            LocalDate validTo) {
    }

    /** A component that posts and has no mapping in force for the legal entity. */
    public record UnmappedComponent(String componentCode, String componentType, boolean system) {
    }

    private final GlMappingStore store;
    private final AuthorizationService authz;

    public GlMappingService(GlMappingStore store, AuthorizationService authz) {
        this.store = store;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public List<MappingView> list(UUID legalEntityId, String componentCode, LocalDate asOf) {
        if (legalEntityId != null) {
            visibleLe(PayrollPermissions.GL_VIEW, legalEntityId);
        }
        Map<UUID, Boolean> visible = new HashMap<>();
        return store.mappings(legalEntityId, upper(componentCode), asOf).stream()
                .filter(r -> r.mapping().legalEntityId() == null || visible.computeIfAbsent(r.mapping()
                        .legalEntityId(), le -> authz.can(PayrollPermissions.GL_VIEW,
                                new AuthorizationTarget.LegalEntity(le))))
                .map(GlMappingService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public MappingView get(UUID id) {
        return view(row(id));
    }

    @PayTransactional
    public MappingView create(MappingInput in) {
        authorise(PayrollPermissions.GL_UPDATE, in.legalEntityId());
        String code = upper(in.componentCode());
        if (code == null) {
            throw ApiException.unprocessable("invalid-gl-mapping", "The component code is required");
        }
        ComponentRef c = store.component(code).orElse(null);
        UUID componentId;
        if (c != null) {
            componentId = c.id();
        } else if (KERNEL_TYPES.containsKey(code)) {
            componentId = store.insertSystemComponent(code, KERNEL_TYPES.get(code));
        } else {
            throw ApiException.unprocessable("unknown-component", "No pay component " + code);
        }
        GlMapping m = mapping(null, in.legalEntityId(), componentId, code, in);
        return view(store.mapping(store.insert(m)).orElseThrow());
    }

    @PayTransactional
    public MappingView update(UUID id, MappingInput in, int version) {
        GlMapping cur = row(id).mapping();
        authorise(PayrollPermissions.GL_UPDATE, cur.legalEntityId());
        GlMapping m = mapping(id, cur.legalEntityId(), cur.componentId(), cur.componentCode(), in);
        if (!store.update(id, m, version)) {
            throw ApiException.conflict("stale-version", "The mapping was changed by someone else; reload it");
        }
        return view(store.mapping(id).orElseThrow());
    }

    /**
     * Components that post (active tenant components except INFORMATION, and the kernel lines that post) without a
     * mapping of any cost category in force for {@code legalEntityId} on {@code asOf}. A mapping of a single cost
     * category covers only that category: the journal reports the rest ({@link Journal#unmapped()}).
     */
    @PayTransactional(readOnly = true)
    public List<UnmappedComponent> unmapped(UUID legalEntityId, LocalDate asOf) {
        visibleLe(PayrollPermissions.GL_VIEW, legalEntityId);
        Set<String> mapped = new java.util.HashSet<>();
        store.mappings(legalEntityId, null, asOf).forEach(r -> mapped.add(r.mapping().componentCode()));
        Map<String, UnmappedComponent> out = new java.util.TreeMap<>();
        for (ComponentRef c : store.activeComponents()) {
            if (!"INFORMATION".equals(c.type()) && !mapped.contains(c.code())
                    && (!KernelCodes.isKernel(c.code()) || KERNEL_MUST_MAP.contains(c.code()))) {
                out.put(c.code(), new UnmappedComponent(c.code(), c.type(), c.system()));
            }
        }
        for (String k : KERNEL_MUST_MAP) {
            if (!mapped.contains(k)) {
                out.putIfAbsent(k, new UnmappedComponent(k, KERNEL_TYPES.get(k), true));
            }
        }
        return List.copyOf(out.values());
    }

    /** A journal of sample lines, to check the mappings of a legal entity before the first export. */
    @PayTransactional(readOnly = true)
    public Journal previewJournal(UUID legalEntityId, LocalDate postingDate, List<ResultLine> lines) {
        visibleLe(PayrollPermissions.GL_VIEW, legalEntityId);
        return buildJournal(legalEntityId, postingDate, lines);
    }

    /**
     * The GL journal of {@code lines} (one legal entity) on {@code postingDate} (US-PAY-102 API). The caller checks
     * {@link Journal#exportable()}: unmapped components ({@code gl-mapping-missing}) block the export.
     */
    @PayTransactional(readOnly = true)
    public Journal buildJournal(UUID legalEntityId, LocalDate postingDate, List<ResultLine> lines) {
        if (legalEntityId == null || postingDate == null) {
            throw ApiException.unprocessable("invalid-journal", "The legal entity and the posting date are required");
        }
        List<GlMapping> mappings = store.mappings(legalEntityId, null, postingDate).stream()
                .map(MappingRow::mapping).toList();
        Map<String, String> names = store.componentNames();
        return GlJournalBuilder.build(legalEntityId, postingDate, mappings, lines, code -> describe(code, names));
    }

    /**
     * The description of a journal line (FE-BUG-019): the component's name, a system component still named after its
     * code (seeded before the names existed) by {@link SystemComponentNames}.
     */
    static String describe(String code, Map<String, String> names) {
        String name = names.get(code);
        if ((name == null || name.equals(code)) && SystemComponentNames.known(code)) {
            return SystemComponentNames.of(code).vi();
        }
        return name == null || name.isBlank() ? code : name;
    }

    // ============================================================================================ helpers

    private static GlMapping mapping(UUID id, UUID le, UUID componentId, String code, MappingInput in) {
        return new GlMapping(id, le, componentId, code, in.costCategory(), in.chartOfAccounts(), in.debitAccount(),
                in.creditAccount(), in.segmentRules(), in.validFrom(), in.validTo());
    }

    /** The mapping, if visible (a legal entity's: {@code pay.gl.view} on it, else 404). */
    private MappingRow row(UUID id) {
        MappingRow r = store.mapping(id).orElseThrow(() -> ApiException.notFound("GL mapping", id));
        UUID le = r.mapping().legalEntityId();
        if (le != null && !authz.can(PayrollPermissions.GL_VIEW, new AuthorizationTarget.LegalEntity(le))) {
            throw ApiException.notFound("GL mapping", id);
        }
        return r;
    }

    private void visibleLe(String permission, UUID le) {
        if (le == null) {
            throw ApiException.unprocessable("invalid-gl-mapping", "The legal entity is required");
        }
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(le))) {
            throw ApiException.notFound("Legal entity", le);
        }
    }

    /** A legal entity's mapping: the permission on it (hidden = 404); a tenant-wide one: the permission tenant-wide. */
    private void authorise(String permission, UUID le) {
        if (le == null) {
            if (!authz.can(permission, new AuthorizationTarget.Tenant())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "forbidden",
                        "Tenant-wide GL mappings need " + permission + " for the whole tenant");
            }
            return;
        }
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(le))) {
            if (authz.can(PayrollPermissions.GL_VIEW, new AuthorizationTarget.LegalEntity(le))) {
                throw new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Missing " + permission);
            }
            throw ApiException.notFound("Legal entity", le);
        }
    }

    private static MappingView view(MappingRow r) {
        GlMapping m = r.mapping();
        return new MappingView(m.id(), m.legalEntityId(), m.componentCode(), m.costCategory(), m.chartOfAccounts(),
                m.debitAccount(), m.creditAccount(), m.segmentRules(), m.validFrom(), m.validTo(), r.version());
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static Map<String, String> kernelTypes() {
        Map<String, String> m = new HashMap<>();
        for (String c : List.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY, KernelCodes.OT_PAY,
                KernelCodes.NIGHT_PAY)) {
            m.put(c, "EARNING");
        }
        for (String c : List.of(KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE, KernelCodes.TU_EE,
                KernelCodes.PIT)) {
            m.put(c, "DEDUCTION");
        }
        for (String c : List.of(KernelCodes.SI_ER, KernelCodes.HI_ER, KernelCodes.UI_ER, KernelCodes.OA_OD_ER,
                KernelCodes.TU_ER)) {
            m.put(c, "EMPLOYER_CONTRIBUTION");
        }
        for (String c : List.of(KernelCodes.NET_PAY, KernelCodes.NET_ROUNDING, KernelCodes.PIT_EMPLOYER_BORNE,
                KernelCodes.UNPAID_DEDUCTION,
                KernelCodes.SI_LEAVE_DAYS)) {
            m.put(c, "INFORMATION");
        }
        return Map.copyOf(m);
    }
}
