package vn.yourhrm.saas.internal.application.analytics;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.reporting.ReportService;
import vn.yourhrm.saas.internal.domain.analytics.Aggregation;
import vn.yourhrm.saas.internal.domain.analytics.Aggregation.Spec;
import vn.yourhrm.saas.internal.domain.analytics.HrMetrics;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.analytics.AnalyticsStore;
import vn.yourhrm.saas.internal.infra.analytics.AnalyticsStore.Dashboard;
import vn.yourhrm.saas.internal.infra.analytics.AnalyticsStore.Design;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Report designer (BR-SAAS-049), role dashboards (BR-SAAS-050) and the HR analytics pack (BR-SAAS-051) over governed
 * datasets ({@link DatasetSource}, D-dev4-12 (b)). Every read runs with the viewer's own permission, data scope and
 * masking, so sharing a design or a dashboard never widens what anyone sees. Designs hold a closed-list spec, never
 * SQL. Dashboard widgets are cached per viewer for {@code yhrm.saas.analytics.dashboard-cache} (default 5 min).
 */
@Service
public class AnalyticsService {

    public static final Set<String> VISUALIZATIONS = Set.of("TABLE", "PIVOT", "BAR", "LINE", "PIE");
    /** The dataset of the HR analytics pack: People's employee list (hire / end dates only are used). */
    static final String EMPLOYEES = "hr.employees";

    public record DesignRequest(String name, String description, String datasetCode, Map<String, Object> parameters,
            String visualization, Spec spec, String visibility) {
    }

    public record DesignView(UUID id, String name, String description, String datasetCode,
            Map<String, Object> parameters, String visualization, Spec spec, String visibility, boolean mine,
            Instant updatedAt) {
    }

    public record PreviewRequest(String datasetCode, Map<String, Object> parameters, Spec spec) {
    }

    /** The result of a design for the viewer. */
    public record Rendered(List<String> columns, List<List<Object>> rows, boolean truncated, boolean datasetTruncated,
            String maskLevel, Instant computedAt) {
    }

    public record Widget(UUID designId, String title, Integer width) {
    }

    /**
     * @param audienceRoles       Core role codes whose holders see the dashboard (D-dev4-16 (c), the default)
     * @param audiencePermissions permission codes whose holders see it (groups that are not an assigned role)
     */
    public record DashboardRequest(String name, List<String> audienceRoles, List<String> audiencePermissions,
            List<Widget> widgets) {
    }

    public record DashboardView(UUID id, String name, List<String> audienceRoles, List<String> audiencePermissions,
            List<Widget> widgets, boolean mine, Instant updatedAt) {
    }

    public record RenderedWidget(Widget widget, String designName, String visualization, Rendered result,
            String error) {
    }

    public record HrMetricsView(String from, String to, List<HrMetrics.Month> months, boolean truncated,
            Instant computedAt) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final TypeReference<List<Widget>> WIDGETS = new TypeReference<>() {
    };

    private final AnalyticsStore store;
    private final DatasetSource datasets;
    private final ReportService reports;
    private final AuthorizationService authz;
    private final ViewerRoles roles;
    private final JsonMapper json;
    private final Cache<String, Rendered> cache;
    private final org.springframework.transaction.support.TransactionTemplate readTx;

    public AnalyticsService(AnalyticsStore store, DatasetSource datasets, ReportService reports,
            AuthorizationService authz, ViewerRoles roles, JsonMapper json,
            @org.springframework.beans.factory.annotation.Qualifier(vn.yourhrm.saas.internal.infra.SaasDb.TX)
            org.springframework.transaction.PlatformTransactionManager tm,
            @Value("${yhrm.saas.analytics.dashboard-cache:5m}") Duration cacheTtl) {
        this.store = store;
        this.datasets = datasets;
        this.reports = reports;
        this.authz = authz;
        this.roles = roles;
        this.json = json;
        this.cache = Caffeine.newBuilder().maximumSize(5_000).expireAfterWrite(cacheTtl).build();
        this.readTx = new org.springframework.transaction.support.TransactionTemplate(tm);
        this.readTx.setReadOnly(true);
    }

    // ================================================================================================ datasets

    public List<ReportService.ModuleReports> datasets() {
        return reports.catalogue(null);
    }

    public ReportService.ReportForm dataset(String code) {
        return reports.form(code);
    }

    // ================================================================================================ designs

    public Rendered preview(PreviewRequest r) {
        if (r == null || r.datasetCode() == null) {
            throw ApiException.unprocessable("invalid-request", "A dataset is required");
        }
        return render(r.datasetCode(), r.parameters(), spec(r.spec()));
    }

    @SaasTransactional(readOnly = true)
    public List<DesignView> designs() {
        UUID me = me();
        return store.designsVisibleTo(me).stream().map(d -> view(d, me)).toList();
    }

    @SaasTransactional(readOnly = true)
    public DesignView design(UUID id) {
        return view(visibleDesign(id), me());
    }

    @SaasTransactional
    public DesignView create(DesignRequest r) {
        Checked c = check(r);
        UUID id = store.insertDesign(TenantContext.current().tenantId(), c.name(), c.description(), r.datasetCode(),
                json.writeValueAsString(c.parameters()), c.visualization(), json.writeValueAsString(c.spec()),
                c.visibility(), me());
        return design(id);
    }

    @SaasTransactional
    public DesignView update(UUID id, DesignRequest r) {
        ownDesign(id);
        Checked c = check(r);
        store.updateDesign(id, c.name(), c.description(), r.datasetCode(), json.writeValueAsString(c.parameters()),
                c.visualization(), json.writeValueAsString(c.spec()), c.visibility());
        return design(id);
    }

    @SaasTransactional
    public void delete(UUID id) {
        ownDesign(id);
        store.deleteDesign(id);
    }

    public Rendered run(UUID id) {
        Design d = readDesign(id);
        return render(d.datasetCode(), parse(d.parametersJson()), json.readValue(d.specJson(), Spec.class));
    }

    // ================================================================================================ dashboards

    /** The dashboards of the viewer: own ones and those shown to a role or a permission the viewer holds. */
    @SaasTransactional(readOnly = true)
    public List<DashboardView> dashboards() {
        UUID me = me();
        return store.dashboards().stream().filter(d -> visible(d, me)).map(d -> view(d, me)).toList();
    }

    @SaasTransactional
    public DashboardView createDashboard(DashboardRequest r) {
        DashboardRequest c = check(r);
        UUID id = store.insertDashboard(TenantContext.current().tenantId(), c.name(), c.audienceRoles(),
                c.audiencePermissions(), json.writeValueAsString(c.widgets()), me());
        return view(store.dashboard(id).orElseThrow(), me());
    }

    @SaasTransactional
    public DashboardView updateDashboard(UUID id, DashboardRequest r) {
        ownDashboard(id);
        DashboardRequest c = check(r);
        store.updateDashboard(id, c.name(), c.audienceRoles(), c.audiencePermissions(),
                json.writeValueAsString(c.widgets()));
        return view(store.dashboard(id).orElseThrow(), me());
    }

    @SaasTransactional
    public void deleteDashboard(UUID id) {
        ownDashboard(id);
        store.deleteDashboard(id);
    }

    /** Every widget run for the viewer (cached per viewer and design version); a failing widget shows its error. */
    public List<RenderedWidget> render(UUID dashboardId) {
        UUID me = me();
        Dashboard d = read(() -> store.dashboard(dashboardId)).filter(x -> visible(x, me))
                .orElseThrow(() -> ApiException.notFound("dashboard", dashboardId));
        List<RenderedWidget> out = new ArrayList<>();
        for (Widget w : json.readValue(d.widgetsJson(), WIDGETS)) {
            Design design = read(() -> store.design(w.designId())).orElse(null);
            if (design == null || !"TENANT".equals(design.visibility()) && !design.ownerUserId().equals(d.ownerUserId())) {
                out.add(new RenderedWidget(w, null, null, null, "design-unavailable"));
                continue;
            }
            String key = TenantContext.current().tenantId() + "|" + me + "|" + design.id() + "|" + design.version();
            try {
                Rendered r = cache.get(key, k -> render(design.datasetCode(), parse(design.parametersJson()),
                        json.readValue(design.specJson(), Spec.class)));
                out.add(new RenderedWidget(w, design.name(), design.visualization(), r, null));
            } catch (ApiException e) {
                out.add(new RenderedWidget(w, design.name(), design.visualization(), null, e.code()));
            }
        }
        return out;
    }

    // ================================================================================================ HR analytics

    /**
     * Headcount, hires, leavers and turnover per month over People's employee list (the viewer's scope applies; only
     * hire and end dates are read). At most 24 months.
     */
    public HrMetricsView hrMetrics(String from, String to, UUID legalEntityId) {
        YearMonth f = month(from, YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).minusMonths(11));
        YearMonth t = month(to, YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")));
        if (t.isBefore(f) || f.plusMonths(23).isBefore(t)) {
            throw ApiException.unprocessable("invalid-period", "Choose 1 to 24 months");
        }
        List<HrMetrics.Period> periods = new ArrayList<>();
        boolean truncated = false;
        for (String status : List.of("ACTIVE", "SUSPENDED", "TERMINATED")) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("status", status);
            if (legalEntityId != null) {
                p.put("legalEntityId", legalEntityId.toString());
            }
            DatasetSource.Dataset ds = datasets.read(EMPLOYEES, p);
            int hire = ds.keys().indexOf("hireDate");
            int end = ds.keys().indexOf("endDate");
            for (List<Object> row : ds.rows()) {
                periods.add(new HrMetrics.Period(row.get(hire) instanceof LocalDate h ? h : null,
                        row.get(end) instanceof LocalDate e ? e : null));
            }
            truncated |= ds.truncated();
        }
        return new HrMetricsView(f.toString(), t.toString(), HrMetrics.monthly(periods, f, t), truncated,
                Instant.now());
    }

    // ================================================================================================ helpers

    private Rendered render(String code, Map<String, Object> parameters, Spec spec) {
        DatasetSource.Dataset ds = datasets.read(code, parameters);
        String problem = Aggregation.problem(spec, ds.keys());
        if (problem != null) {
            throw ApiException.unprocessable("invalid-spec", problem);
        }
        Aggregation.Result r = Aggregation.run(spec, ds.keys(), ds.rows());
        return new Rendered(r.columns(), r.rows(), r.truncated(), ds.truncated(), ds.maskLevel(), Instant.now());
    }

    private record Checked(String name, String description, Map<String, Object> parameters, String visualization,
            Spec spec, String visibility) {
    }

    private Checked check(DesignRequest r) {
        if (r == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String name = name(r.name());
        String vis = r.visualization() == null ? "TABLE" : r.visualization();
        if (!VISUALIZATIONS.contains(vis)) {
            throw ApiException.unprocessable("invalid-visualization", "Unknown visualization " + vis);
        }
        String visibility = r.visibility() == null ? "PRIVATE" : r.visibility();
        if (!Set.of("PRIVATE", "TENANT").contains(visibility)) {
            throw ApiException.unprocessable("invalid-visibility", "visibility is PRIVATE or TENANT");
        }
        if (r.datasetCode() == null) {
            throw ApiException.unprocessable("invalid-request", "A dataset is required");
        }
        ReportService.ReportForm form = reports.form(r.datasetCode()); // 404 when the designer may not use it
        Spec spec = spec(r.spec());
        String problem = Aggregation.problem(spec, form.columns().stream().map(c -> c.key()).toList());
        if (problem != null) {
            throw ApiException.unprocessable("invalid-spec", problem);
        }
        String description = r.description() == null || r.description().isBlank() ? null : r.description().strip();
        if (description != null && description.length() > 500) {
            throw ApiException.unprocessable("invalid-description", "The description has at most 500 characters");
        }
        return new Checked(name, description, r.parameters() == null ? Map.of() : r.parameters(), vis, spec,
                visibility);
    }

    private static Spec spec(Spec s) {
        if (s == null) {
            return new Spec(List.of(), List.of(), List.of(), null, false, 1000);
        }
        return s;
    }

    private DashboardRequest check(DashboardRequest r) {
        if (r == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        List<String> audience = r.audiencePermissions() == null ? List.of() : r.audiencePermissions().stream()
                .map(String::strip).distinct().toList();
        for (String p : audience) {
            if (!p.matches("[a-z]+\\.[a-z0-9_]+\\.[a-z_]+")) {
                throw ApiException.unprocessable("invalid-audience", "Unknown permission " + p);
            }
        }
        List<String> roleCodes = r.audienceRoles() == null ? List.of() : r.audienceRoles().stream()
                .filter(x -> x != null && !x.isBlank()).map(String::strip).distinct().toList();
        for (String code : roleCodes) {
            if (!code.matches("[A-Za-z0-9_.\\-]{1,64}")) {
                throw ApiException.unprocessable("invalid-audience", "Unknown role " + code);
            }
        }
        boolean shared = !audience.isEmpty() || !roleCodes.isEmpty();
        List<Widget> widgets = r.widgets() == null ? List.of() : r.widgets();
        if (widgets.size() > 12) {
            throw ApiException.unprocessable("too-many-widgets", "At most 12 widgets");
        }
        UUID me = me();
        List<Widget> clean = new ArrayList<>();
        for (Widget w : widgets) {
            Design d = w.designId() == null ? null : store.design(w.designId()).orElse(null);
            if (d == null || !d.ownerUserId().equals(me) && !"TENANT".equals(d.visibility())) {
                throw ApiException.unprocessable("unknown-design", "Unknown design " + w.designId());
            }
            if (shared && !"TENANT".equals(d.visibility())) {
                throw ApiException.unprocessable("design-not-shared",
                        "A dashboard shown to others may only use designs shared with the company");
            }
            int width = w.width() == null ? 12 : Math.clamp(w.width(), 3, 24);
            clean.add(new Widget(w.designId(), w.title() == null || w.title().isBlank() ? null : w.title().strip(),
                    width));
        }
        return new DashboardRequest(name(r.name()), roleCodes, audience, clean);
    }

    /** Owner, or holder of one of the audience roles (today), or of one of the audience permissions. */
    private boolean visible(Dashboard d, UUID me) {
        if (d.ownerUserId().equals(me)) {
            return true;
        }
        if (!d.audienceRoles().isEmpty()) {
            Set<String> held = roles.of(TenantContext.current().tenantId(), me);
            if (d.audienceRoles().stream().anyMatch(held::contains)) {
                return true;
            }
        }
        return d.audiencePermissions().stream().anyMatch(authz::hasPermission);
    }

    /** The roles the share picker offers (Core's catalogue, else the role codes held in the tenant today). */
    public List<vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.RoleOption> audienceRoles() {
        return roles.catalogue(TenantContext.current().tenantId());
    }

    /** A short read-only saas transaction (no transaction is held while a dataset is read). */
    private <T> T read(java.util.function.Supplier<T> op) {
        return readTx.execute(st -> op.get());
    }

    private Design readDesign(UUID id) {
        return read(() -> visibleDesign(id));
    }

    private Design visibleDesign(UUID id) {
        UUID me = me();
        return store.design(id).filter(d -> d.ownerUserId().equals(me) || "TENANT".equals(d.visibility()))
                .orElseThrow(() -> ApiException.notFound("report design", id));
    }

    private Design ownDesign(UUID id) {
        Design d = visibleDesign(id);
        if (!d.ownerUserId().equals(me())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not-owner", "Only the owner changes a design");
        }
        return d;
    }

    private Dashboard ownDashboard(UUID id) {
        UUID me = me();
        Dashboard d = store.dashboard(id).filter(x -> visible(x, me))
                .orElseThrow(() -> ApiException.notFound("dashboard", id));
        if (!d.ownerUserId().equals(me)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not-owner", "Only the owner changes a dashboard");
        }
        return d;
    }

    private DesignView view(Design d, UUID me) {
        return new DesignView(d.id(), d.name(), d.description(), d.datasetCode(), parse(d.parametersJson()),
                d.visualization(), json.readValue(d.specJson(), Spec.class), d.visibility(),
                d.ownerUserId().equals(me), d.updatedAt());
    }

    private DashboardView view(Dashboard d, UUID me) {
        return new DashboardView(d.id(), d.name(), d.audienceRoles(), d.audiencePermissions(),
                json.readValue(d.widgetsJson(), WIDGETS), d.ownerUserId().equals(me), d.updatedAt());
    }

    private Map<String, Object> parse(String text) {
        return text == null || text.isBlank() ? Map.of() : json.readValue(text, MAP);
    }

    private static YearMonth month(String text, YearMonth fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return YearMonth.parse(text.strip());
        } catch (DateTimeParseException e) {
            throw ApiException.unprocessable("invalid-period", "Months are written yyyy-MM");
        }
    }

    private static String name(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 120) {
            throw ApiException.unprocessable("name-required", "A name of at most 120 characters is required");
        }
        return name.strip();
    }

    private static UUID me() {
        UUID u = TenantContext.current().userAccountId();
        if (u == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "user-required", "A signed-in user is required");
        }
        return u;
    }
}
