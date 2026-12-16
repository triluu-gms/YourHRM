package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.InvoiceStatusChanged;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.Issued;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.LineItem;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.Party;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.ProviderException;
import vn.yourhrm.saas.internal.application.billing.EInvoiceProvider.Reference;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods.Period;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Item;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Promo;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Result;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Sub;
import vn.yourhrm.saas.internal.domain.billing.Pricing;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Price;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Entry;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PriceBook;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.InvoiceRow;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.LineRow;
import vn.yourhrm.saas.internal.infra.billing.InvoiceStore.NewInvoice;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Subscription;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.SubscriptionItem;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.BillingParty;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.saas.internal.infra.usage.UsageStore.UsageRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Subscription invoices and VN e-invoices (BR-SAAS-014/015, P2 per R3-01).
 * <ul>
 *   <li><b>Draft</b>: for a tenant and billing period (calendar month / quarter / year of the subscription's cycle,
 *       billed in arrears, D-dev1-04) the {@link InvoiceCalculator} prices every subscription item active in the
 *       period from the subscription's price book (or the default book), the month-end billable headcount (D-10) and
 *       the metered counters (BR-SAAS-013), with promotions and the prepay discount. Re-generating a draft replaces
 *       it; an issued period is never re-generated.</li>
 *   <li><b>Issue</b>: the {@link EInvoiceProvider} signs it and returns series / number / tax-authority code; the
 *       invoice gets its due date (payment terms of the contract, else {@code yhrm.saas.billing.payment-terms-days}),
 *       a payment reference for bank transfers and becomes immutable; the usage months it billed are frozen. A
 *       provider failure keeps the draft (FAILED + error) so it can be issued again.</li>
 *   <li><b>Corrections</b> (Decree 123/2020 as amended by Decree 70/2025 [verify-legal]): an issued invoice is never
 *       changed or deleted. An ADJUSTMENT invoice (hoa don dieu chinh) carries signed amounts and changes what the
 *       original owes; a REPLACEMENT invoice (hoa don thay the) carries the full new content (recalculated, or the
 *       lines given), takes over what was paid and marks the original REPLACED. Both name the original and the reason
 *       agreed with the buyer.</li>
 * </ul>
 * Each issue goes to the platform audit, the outbox ({@code saas.InvoiceStatusChanged}) and the buyer's e-mail.
 */
@Service
public class InvoiceService {

    private static final Logger log = LoggerFactory.getLogger(InvoiceService.class);

    public record InvoiceView(InvoiceRow invoice, BigDecimal balance, List<LineRow> lines) {
    }

    /** A line of a correction: signed amount for an ADJUSTMENT, positive for a REPLACEMENT. */
    public record LineInput(String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal amount) {
    }

    public record CorrectionInput(String reason, List<LineInput> lines) {
    }

    /** An invoice computed without being stored (preview of a plan change, BR-SAAS-011). */
    public record Quote(LocalDate periodFrom, LocalDate periodTo, List<InvoiceCalculator.Line> lines,
            BigDecimal subtotal, BigDecimal vat, BigDecimal total, List<String> warnings) {
    }

    public record RunReport(LocalDate periodFrom, int drafts, int skipped, List<String> errors) {
    }

    private static final Set<String> BILLED_STATUSES = Set.of("ACTIVE", "PAST_DUE", "EXPIRED");

    private final InvoiceStore store;
    private final CommercialStore commercial;
    private final CatalogueStore catalogue;
    private final UsageStore usage;
    private final TenantStore tenants;
    private final EInvoiceProvider provider;
    private final PlatformAudit audit;
    private final PlatformOutbox outbox;
    private final BillingNotices notices;
    private final BusinessClock clock;
    private final BillingExclusions exclusions;
    private final JsonMapper json;
    private final int defaultTerms;
    private final CreditService credits;
    private final vn.yourhrm.saas.internal.infra.billing.EInvoiceSeriesStore seriesStore;
    private final String sellerTaxCode;
    private final boolean requireSeries;

    public InvoiceService(InvoiceStore store, CommercialStore commercial, CatalogueStore catalogue, UsageStore usage,
            TenantStore tenants, EInvoiceProvider provider, PlatformAudit audit, PlatformOutbox outbox,
            BillingNotices notices, BusinessClock clock, JsonMapper json,
            @Value("${yhrm.saas.billing.payment-terms-days:15}") int defaultTerms, CreditService credits,
            vn.yourhrm.saas.internal.infra.billing.EInvoiceSeriesStore seriesStore,
            @Value("${yhrm.saas.billing.seller.tax-code:}") String sellerTaxCode,
            @Value("${yhrm.saas.billing.einvoice.require-series:false}") boolean requireSeries,
            BillingExclusions exclusions) {
        this.exclusions = exclusions;
        this.seriesStore = seriesStore;
        this.sellerTaxCode = sellerTaxCode;
        this.requireSeries = requireSeries;
        this.credits = credits;
        this.store = store;
        this.commercial = commercial;
        this.catalogue = catalogue;
        this.usage = usage;
        this.tenants = tenants;
        this.provider = provider;
        this.audit = audit;
        this.outbox = outbox;
        this.notices = notices;
        this.clock = clock;
        this.json = json;
        this.defaultTerms = defaultTerms;
    }

    // ------------------------------------------------------------------------------------------------ drafts

    /** The draft invoice of the billing period that contains {@code day} (re-generated when a draft exists). */
    @PlatformTransactional
    public InvoiceView generate(UUID tenantId, LocalDate day) {
        commercial.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (exclusions.excluded(tenantId)) {
            throw ApiException.unprocessable("billing-excluded", "The tenant is not billed (sandbox)");
        }
        return draft(tenantId, day).orElseThrow(() -> ApiException.unprocessable("nothing-to-invoice",
                "The tenant has no billable subscription in the period of " + day));
    }

    /**
     * Drafts for every billable tenant whose period ended the day before {@code runDay} (the billing job runs on the
     * first day of a month; quarterly / annual subscriptions only get one at the end of their period). One tenant
     * failing does not stop the others.
     */
    public RunReport generateDue(LocalDate runDay, java.util.function.Function<UUID, Optional<InvoiceView>> perTenant) {
        LocalDate lastDay = runDay.minusDays(1);
        LocalDate from = lastDay.withDayOfMonth(1);
        int drafts = 0;
        int skipped = 0;
        List<String> errors = new ArrayList<>();
        for (UUID t : store.billableTenants(from, lastDay)) {
            // a tenant excluded from billing (sandbox, D-dev2-20) gets no invoice
            if (exclusions.excluded(t)) {
                skipped++;
                continue;
            }
            try {
                if (perTenant.apply(t).isPresent()) {
                    drafts++;
                } else {
                    skipped++;
                }
            } catch (RuntimeException e) {
                errors.add(t + ": " + e.getMessage());
                log.warn("Invoice draft of tenant {} for the period ending {} failed", t, lastDay, e);
            }
        }
        return new RunReport(from, drafts, skipped, List.copyOf(errors));
    }

    /** The job's per-tenant step: a draft only when the tenant's period ends on {@code lastDay}. */
    @PlatformTransactional
    public Optional<InvoiceView> draftIfPeriodEnded(UUID tenantId, LocalDate lastDay) {
        Optional<Subscription> sub = billedSubscriptions(tenantId, lastDay.withDayOfMonth(1), lastDay).stream()
                .findFirst();
        if (sub.isEmpty() || !BillingPeriods.period(sub.get().billingCycle(), lastDay).end().equals(lastDay)) {
            return Optional.empty();
        }
        Optional<InvoiceRow> existing = store.original(tenantId,
                BillingPeriods.period(sub.get().billingCycle(), lastDay).start());
        if (existing.isPresent()) {
            return Optional.empty();
        }
        return draft(tenantId, lastDay);
    }

    private Optional<InvoiceView> draft(UUID tenantId, LocalDate day) {
        List<Subscription> subs = billedSubscriptions(tenantId, null, null);
        Subscription lead = subs.stream().filter(s -> !s.startDate().isAfter(day)
                        && (s.endDate() == null || !s.endDate().isBefore(day.withDayOfMonth(1))))
                .findFirst().orElse(subs.isEmpty() ? null : subs.getFirst());
        if (lead == null) {
            return Optional.empty();
        }
        Period period = BillingPeriods.period(lead.billingCycle(), day);
        Optional<InvoiceRow> existing = store.original(tenantId, period.start());
        if (existing.isPresent()) {
            if (!"DRAFT".equals(existing.get().status())) {
                throw ApiException.conflict("invoice-issued", "Invoice " + existing.get().invoiceNo()
                        + " of this period is " + existing.get().status() + "; correct it by adjustment or replacement");
            }
            store.deleteDraft(tenantId, existing.get().id());
        }
        Calc calc = calculate(tenantId, period, lead.billingCycle(), null);
        if (calc.result().lines().isEmpty()) {
            return Optional.empty();
        }
        BillingParty buyer = buyer(tenantId);
        UUID id = store.insert(new NewInvoice(tenantId, store.nextInvoiceNo(period.start()), "ORIGINAL", null, null,
                lead.id(), buyer.id(), lead.billingCycle(), clock.today(), period.start(), period.end(),
                calc.result().subtotal(), calc.result().vat(), calc.result().total(), buyer.buyerTaxCode(),
                buyer.buyerName(), buyer.buyerAddress(), buyer.einvoiceEmail(), calc.book().vatCategory(), null,
                json.writeValueAsString(calc.result().warnings()), PlatformContext.operatorId()));
        int no = 1;
        for (InvoiceCalculator.Line l : calc.result().lines()) {
            store.insertLine(tenantId, id, new LineRow(no++, l.itemCode(), l.description(), l.quantity(),
                    l.unitPrice(), l.amount(), calc.book().vatRate(), calc.book().vatCategory(), null, l.month()));
        }
        return Optional.of(view(tenantId, id));
    }

    /** A priced period without storing anything (BR-SAAS-011 preview); {@code subs} null = the stored ones. */
    @PlatformTransactional(readOnly = true)
    public Quote quote(UUID tenantId, Period period, String cycle, List<Sub> subs) {
        Calc c = calculate(tenantId, period, cycle, subs);
        return new Quote(period.start(), period.end(), c.result().lines(), c.result().subtotal(), c.result().vat(),
                c.result().total(), c.result().warnings());
    }

    /** The subscriptions of the tenant as calculator input (BR-SAAS-011 builds a hypothetical list from it). */
    public List<Sub> subs(UUID tenantId) {
        Map<UUID, List<SubscriptionItem>> items = new HashMap<>();
        for (SubscriptionItem i : commercial.items(tenantId)) {
            items.computeIfAbsent(i.subscriptionId(), k -> new ArrayList<>()).add(i);
        }
        List<Sub> out = new ArrayList<>();
        for (Subscription s : billedSubscriptions(tenantId, null, null)) {
            List<Item> its = new ArrayList<>();
            for (SubscriptionItem i : items.getOrDefault(s.id(), List.of())) {
                its.add(new Item(i.itemCode(), i.quantityBasis(), i.startDate(), i.endDate(), i.priceOverrideAmount(),
                        i.committedSeats()));
            }
            if (its.isEmpty()) {
                catalogue.version(s.planVersionId()).ifPresent(v -> json.readTree(v.modules()).forEach(
                        m -> its.add(new Item(m.asString(), null, s.startDate(), s.endDate(), null, null))));
            }
            out.add(new Sub(s.planCode(), s.startDate(), s.endDate(), s.committedSeats(), its));
        }
        return out;
    }

    private record Calc(Result result, PriceBook book) {
    }

    private Calc calculate(UUID tenantId, Period period, String cycle, List<Sub> subsOverride) {
        List<Subscription> stored = billedSubscriptions(tenantId, period.start(), period.end());
        PriceBook book = stored.stream().map(s -> commercial.priceBookOf(tenantId, s.id()))
                .filter(java.util.Objects::nonNull).findFirst().flatMap(catalogue::book)
                // e.g. converting an expired trial: the book agreed on the tenant's latest subscription
                .or(() -> commercial.subscriptions(tenantId, false).stream()
                        .map(s -> commercial.priceBookOf(tenantId, s.id())).filter(java.util.Objects::nonNull)
                        .findFirst().flatMap(catalogue::book))
                .or(() -> catalogue.defaultBook(period.start()))
                .orElseThrow(() -> ApiException.unprocessable("no-price-book",
                        "No price book applies on " + period.start() + "; publish a default price book"));
        List<Entry> entries = catalogue.entries(book.id());
        InvoiceCalculator.PriceList prices = (item, plan) -> entries.stream()
                .filter(e -> e.itemCode().equals(item) && (e.planCode() == null || e.planCode().equals(plan)))
                .min(Comparator.comparing(e -> e.planCode() == null ? 1 : 0))
                .map(e -> new Price(e.itemCode(), e.pricingModel(), e.unitPrice(), e.minimumMonthly(), e.tiers()));
        Map<YearMonth, Map<String, BigDecimal>> billable = new LinkedHashMap<>();
        Map<YearMonth, Map<String, BigDecimal>> counters = new LinkedHashMap<>();
        for (YearMonth m : period.months()) {
            Map<String, BigDecimal> b = new HashMap<>();
            Map<String, BigDecimal> c = new HashMap<>();
            for (UsageRow r : usage.month(tenantId, m.atDay(1))) {
                if ("BILLABLE_PERSON".equals(r.metric())) {
                    if (r.measuredOn().equals(m.atEndOfMonth()) && r.module() != null) {
                        b.merge(r.module(), r.quantity(), BigDecimal::add);
                    }
                } else if (!UsageMeteringService.GAUGES.contains(r.metric())) {
                    c.merge(r.metric(), r.quantity(), BigDecimal::add);
                }
            }
            billable.put(m, b);
            counters.put(m, c);
        }
        List<Promo> promos = catalogue.redemptions(tenantId).stream()
                .map(r -> new Promo(r.code(), r.discountType(), r.discountValue(), r.appliesTo(), r.validFrom(),
                        r.validTo(), r.stackable()))
                .toList();
        BigDecimal cycleDiscount = switch (cycle == null ? "MONTHLY" : cycle) {
            case "QUARTERLY" -> book.quarterlyDiscountRate();
            case "ANNUAL" -> book.annualDiscountRate();
            default -> BigDecimal.ZERO;
        };
        List<Sub> subs = subsOverride != null ? subsOverride : subs(tenantId);
        Result r = InvoiceCalculator.calculate(new InvoiceCalculator.Input(period, cycle, subs, prices, billable,
                counters, promos, cycleDiscount, book.vatRate()));
        return new Calc(r, book);
    }

    /** Paid subscriptions (trials are free), newest first; restricted to those overlapping from..to when given. */
    private List<Subscription> billedSubscriptions(UUID tenantId, LocalDate from, LocalDate to) {
        return commercial.subscriptions(tenantId, false).stream()
                .filter(s -> BILLED_STATUSES.contains(s.status()))
                .filter(s -> from == null || ((s.endDate() == null || !s.endDate().isBefore(from))
                        && !s.startDate().isAfter(to)))
                .toList();
    }

    private BillingParty buyer(UUID tenantId) {
        return tenants.billingParties(tenantId).stream().filter(BillingParty::active).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("no-billing-party",
                        "The tenant has no active billing party (MST, name, address) to invoice"));
    }

    @PlatformTransactional
    public void deleteDraft(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = store.lock(tenantId, invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        if (!"DRAFT".equals(i.status())) {
            throw ApiException.conflict("invoice-immutable", "Invoice " + i.invoiceNo() + " is " + i.status()
                    + "; an issued invoice is corrected by adjustment or replacement");
        }
        if ("PENDING".equals(i.einvoiceStatus())) {
            throw ApiException.conflict("einvoice-pending", "Invoice " + i.invoiceNo()
                    + " is being issued by the e-invoice provider; wait for the outcome");
        }
        store.deleteDraft(tenantId, invoiceId);
        audit.record("INVOICE_DRAFT_DELETED", tenantId, Map.of("invoiceNo", i.invoiceNo()));
    }

    // ------------------------------------------------------------------------------------------------ issue

    /**
     * Approves a draft for issuing (D-dev1-08: by the commercial admin): checks it and marks the e-invoice PENDING.
     * The provider is called after this transaction by {@link EInvoiceDispatcher} (D-dev1-10), never inside it.
     */
    @PlatformTransactional
    public InvoiceView approve(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = store.lock(tenantId, invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        if (!"DRAFT".equals(i.status())) {
            throw ApiException.conflict("invoice-not-draft", "Invoice " + i.invoiceNo() + " is " + i.status());
        }
        List<LineRow> lines = store.lines(tenantId, invoiceId);
        if (lines.isEmpty()) {
            throw ApiException.unprocessable("invoice-empty", "An invoice needs at least one line");
        }
        if (i.vatCategory() == null || lines.stream().anyMatch(l -> l.vatCategory() == null)) {
            // D-dev1-02 [verify-legal]: the price book declares no VAT group; fix the book, then replace the draft
            throw ApiException.unprocessable("vat-category-missing",
                    "The price book of invoice " + i.invoiceNo() + " declares no VAT group (vatCategory)");
        }
        series(clock.today());   // refuses early when a series is required and missing
        if (!"PENDING".equals(i.einvoiceStatus())) {
            store.markPending(tenantId, invoiceId, provider.code());
            audit.record("INVOICE_APPROVED", tenantId, Map.of("invoiceNo", i.invoiceNo()));
        }
        return view(tenantId, invoiceId);
    }

    @PlatformTransactional(readOnly = true)
    public List<UUID[]> pendingDue(java.time.Instant now) {
        return store.pendingDue(now, 100);
    }

    /** The provider request of a pending draft, or null when it is no longer pending. */
    @PlatformTransactional(readOnly = true)
    public EInvoiceProvider.Request pendingRequest(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = store.invoice(tenantId, invoiceId).orElse(null);
        if (i == null || !"DRAFT".equals(i.status()) || !"PENDING".equals(i.einvoiceStatus())) {
            return null;
        }
        return request(i, store.lines(tenantId, invoiceId), null);
    }

    /** The provider issued the pending draft. */
    @PlatformTransactional
    public void completeIssue(UUID tenantId, UUID invoiceId, Issued issued) {
        InvoiceRow i = store.lock(tenantId, invoiceId).orElseThrow();
        if (!"DRAFT".equals(i.status()) || !"PENDING".equals(i.einvoiceStatus())) {
            return;
        }
        markIssued(i, issued);
        if ("ORIGINAL".equals(i.kind())) {
            usage.freeze(tenantId, i.periodFrom().withDayOfMonth(1), i.periodTo().withDayOfMonth(1), invoiceId);
        }
        credits.allocate(tenantId);   // a credit balance pays the new invoice (D-dev1-14)
    }

    /** The provider refused or failed: retried with back-off, FAILED ("dead") after {@code maxAttempts}. */
    @PlatformTransactional
    public void issueFailed(UUID tenantId, UUID invoiceId, String error, int maxAttempts) {
        InvoiceRow i = store.lock(tenantId, invoiceId).orElseThrow();
        if (!"DRAFT".equals(i.status()) || !"PENDING".equals(i.einvoiceStatus())) {
            return;
        }
        int attempts = store.attempts(tenantId, invoiceId) + 1;
        if (attempts >= maxAttempts) {
            store.markEinvoiceFailed(tenantId, invoiceId, provider.code(), error);
            audit.record("INVOICE_EINVOICE_FAILED", tenantId, Map.of("invoiceNo", i.invoiceNo(),
                    "error", String.valueOf(error), "attempts", attempts));
        } else {
            store.attemptFailed(tenantId, invoiceId, error,
                    clock.now().plus(java.time.Duration.ofMinutes(5L << Math.min(attempts - 1, 6))));
        }
    }

    private void markIssued(InvoiceRow i, Issued issued) {
        LocalDate today = clock.today();
        Integer contractTerms = store.profile(i.tenantId()).map(InvoiceStore.Profile::paymentTermsDays).orElse(null);
        int terms = contractTerms == null ? defaultTerms : contractTerms;
        String ref = "YH" + i.invoiceNo().replaceAll("[^0-9]", "");
        store.markIssued(i.tenantId(), i.id(), today, today.plusDays(terms), ref, provider.code(), issued.series(),
                issued.number(), issued.taxAuthorityCode(), issued.lookupCode(), PlatformContext.operatorId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("invoiceNo", i.invoiceNo());
        detail.put("kind", i.kind());
        detail.put("einvoice", issued.series() + "/" + issued.number());
        audit.record("INVOICE_ISSUED", i.tenantId(), detail);
        outbox.publish(new InvoiceStatusChanged(i.tenantId(), i.id(), i.kind(), "ISSUED", today));
        notices.send(i.tenantId(), "INVOICE_ISSUED", i.id(), i.buyerEmail(),
                "Hóa đơn điện tử " + issued.series() + " số " + issued.number() + " / E-invoice issued",
                """
                        Kính gửi %s,

                        YourHRM đã phát hành hóa đơn điện tử ký hiệu %s số %s, mã tra cứu %s,
                        kỳ %s – %s, tổng tiền %s VND, hạn thanh toán %s.
                        Nội dung chuyển khoản: %s

                        Dear customer, your e-invoice %s/%s (lookup code %s) for %s – %s, total %s VND, is due on %s.
                        Bank transfer reference: %s
                        """.formatted(i.buyerName(), issued.series(), issued.number(), issued.lookupCode(),
                        i.periodFrom(), i.periodTo(), i.total().toBigInteger(), today.plusDays(terms), ref,
                        issued.series(), issued.number(), issued.lookupCode(), i.periodFrom(), i.periodTo(),
                        i.total().toBigInteger(), today.plusDays(terms), ref));
    }

    private EInvoiceProvider.Request request(InvoiceRow i, List<LineRow> lines, InvoiceRow original) {
        Reference ref = original == null ? null : new Reference(original.einvoiceSeries(), original.einvoiceNo(),
                original.issueDate(), i.reason());
        return new EInvoiceProvider.Request(i.invoiceNo(), i.kind(), clock.today(),
                new Party(i.buyerTaxCode(), i.buyerName(), i.buyerAddress(), i.buyerEmail()),
                lines.stream().map(l -> new LineItem(l.lineNo(), l.description(), l.quantity(), l.unitPrice(),
                        l.amount(), l.vatCategory(), l.vatRate())).toList(),
                i.subtotal(), i.vat(), i.total(), i.currency(), ref, series(clock.today()));
    }

    /** The seller's active series for the year (D-dev1-10); null = the provider's default unless one is required. */
    private EInvoiceProvider.Series series(LocalDate day) {
        if (sellerTaxCode == null || sellerTaxCode.isBlank()) {
            if (requireSeries) {
                throw ApiException.unprocessable("einvoice-series-missing", "yhrm.saas.billing.seller.tax-code is not set");
            }
            return null;
        }
        return seriesStore.active(sellerTaxCode, day.getYear())
                .map(r -> new EInvoiceProvider.Series(r.sellerTaxCode(), r.templateNo(), r.series(),
                        r.withTaxAuthorityCode()))
                .or(() -> {
                    if (requireSeries) {
                        throw ApiException.unprocessable("einvoice-series-missing", "No e-invoice series of "
                                + sellerTaxCode + " for " + day.getYear());
                    }
                    return java.util.Optional.empty();
                }).orElse(null);
    }

    // ------------------------------------------------------------------------------------------------ corrections

    /** An ADJUSTMENT invoice with signed amounts, issued at once; the original then owes total + adjustments. */
    @PlatformTransactional
    public InvoiceView adjust(UUID tenantId, UUID invoiceId, CorrectionInput in) {
        InvoiceRow o = issuedOriginal(tenantId, invoiceId);
        String reason = reason(in);
        if (in.lines() == null || in.lines().isEmpty()) {
            throw ApiException.unprocessable("invalid-adjustment", "An adjustment needs at least one line");
        }
        List<LineRow> lines = correctionLines(tenantId, o, in.lines(), true);
        UUID id = insertCorrection(o, "ADJUSTMENT", reason, lines);
        InvoiceRow adj = issueCorrection(tenantId, id, o);
        if (adj.total().signum() < 0) {
            // downward: lowers what the original owes; what it was paid beyond becomes a credit (D-dev1-09)
            store.addAdjustment(tenantId, o.id(), adj.total());
            settle(tenantId, o.id());
            credits.takeExcess(tenantId, o.id(), "ADJUSTMENT", null);
        } else {
            // upward: the adjustment invoice is a new receivable, overdue from its own due date (D-dev1-09)
            credits.allocate(tenantId);
        }
        outbox.publish(new InvoiceStatusChanged(tenantId, o.id(), o.kind(), "ADJUSTED", clock.today()));
        return view(tenantId, id);
    }

    /**
     * A REPLACEMENT invoice: the lines given, or the period recalculated from today's data (e.g. a corrected billable
     * headcount entered as a MANUAL_ADJUSTMENT usage row). Takes over what the original was paid; the original
     * becomes REPLACED.
     */
    @PlatformTransactional
    public InvoiceView replace(UUID tenantId, UUID invoiceId, CorrectionInput in) {
        InvoiceRow o = issuedOriginal(tenantId, invoiceId);
        String reason = reason(in);
        List<LineRow> lines;
        if (in.lines() != null && !in.lines().isEmpty()) {
            lines = correctionLines(tenantId, o, in.lines(), false);
        } else {
            Calc c = calculate(tenantId, new Period(o.periodFrom(), o.periodTo()), o.billingCycle(), null);
            lines = new ArrayList<>();
            int no = 1;
            for (InvoiceCalculator.Line l : c.result().lines()) {
                lines.add(new LineRow(no++, l.itemCode(), l.description(), l.quantity(), l.unitPrice(), l.amount(),
                        c.book().vatRate(), c.book().vatCategory(), null, l.month()));
            }
            if (lines.isEmpty()) {
                throw ApiException.unprocessable("invalid-replacement", "The recalculated period has no line");
            }
        }
        UUID id = insertCorrection(o, "REPLACEMENT", reason, lines);
        issueCorrection(tenantId, id, o);
        BigDecimal paid = o.paidAmount();
        if (paid.signum() > 0) {
            store.addPaid(tenantId, o.id(), paid.negate());
            store.addPaid(tenantId, id, paid);
        }
        store.setStatus(tenantId, o.id(), "REPLACED");
        settle(tenantId, id);
        credits.takeExcess(tenantId, id, "REPLACEMENT", null);
        outbox.publish(new InvoiceStatusChanged(tenantId, o.id(), o.kind(), "REPLACED", clock.today()));
        return view(tenantId, id);
    }

    private InvoiceRow issuedOriginal(UUID tenantId, UUID invoiceId) {
        InvoiceRow o = store.lock(tenantId, invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        if (!Set.of("ISSUED", "SENT", "PAID").contains(o.status()) || !"ISSUED".equals(o.einvoiceStatus())) {
            throw ApiException.conflict("invoice-not-issued", "Invoice " + o.invoiceNo() + " is " + o.status()
                    + "; only an issued e-invoice is adjusted or replaced");
        }
        return o;
    }

    private static String reason(CorrectionInput in) {
        if (in == null || in.reason() == null || in.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required",
                    "The reason agreed with the buyer is required on an adjustment or replacement");
        }
        return in.reason().strip();
    }

    private List<LineRow> correctionLines(UUID tenantId, InvoiceRow o, List<LineInput> in, boolean signed) {
        List<LineRow> origin = store.lines(tenantId, o.id());
        BigDecimal rate = origin.isEmpty() ? BigDecimal.ZERO : origin.getFirst().vatRate();
        List<LineRow> out = new ArrayList<>();
        int no = 1;
        for (LineInput l : in) {
            if (l == null || l.description() == null || l.description().isBlank() || l.amount() == null
                    || l.amount().signum() == 0 || (!signed && l.amount().signum() < 0)) {
                throw ApiException.unprocessable("invalid-line", signed
                        ? "Each adjustment line needs a description and a non-zero signed amount"
                        : "Each replacement line needs a description and a positive amount");
            }
            BigDecimal amount = Pricing.vnd(l.amount());
            BigDecimal q = l.quantity() == null ? BigDecimal.ONE : l.quantity();
            BigDecimal price = l.unitPrice() == null ? amount : l.unitPrice();
            out.add(new LineRow(no++, l.itemCode() == null ? "adjustment" : l.itemCode(), l.description().strip(), q,
                    price, amount, rate, o.vatCategory(), null, null));
        }
        return out;
    }

    private UUID insertCorrection(InvoiceRow o, String kind, String reason, List<LineRow> lines) {
        BigDecimal subtotal = lines.stream().map(LineRow::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal rate = lines.getFirst().vatRate();
        BigDecimal vat = Pricing.vnd(subtotal.multiply(rate));
        UUID id = store.insert(new NewInvoice(o.tenantId(), store.nextInvoiceNo(o.periodFrom()), kind,
                "ADJUSTMENT".equals(kind) ? o.id() : null, "REPLACEMENT".equals(kind) ? o.id() : null,
                o.subscriptionId(), o.billingPartyId(), o.billingCycle(), clock.today(), o.periodFrom(), o.periodTo(),
                subtotal, vat, subtotal.add(vat), o.buyerTaxCode(), o.buyerName(), o.buyerAddress(), o.buyerEmail(),
                o.vatCategory(), reason, "[]", PlatformContext.operatorId()));
        for (LineRow l : lines) {
            store.insertLine(o.tenantId(), id, l);
        }
        return id;
    }

    private InvoiceRow issueCorrection(UUID tenantId, UUID id, InvoiceRow original) {
        InvoiceRow c = store.lock(tenantId, id).orElseThrow();
        Issued issued;
        try {
            issued = provider.issue(request(c, store.lines(tenantId, id), original));
        } catch (ProviderException e) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "einvoice-provider-failed",
                    "The e-invoice provider refused the " + c.kind().toLowerCase() + ": " + e.getMessage()
                            + "; nothing was changed", Map.of());
        }
        markIssued(c, issued);
        return store.invoice(tenantId, id).orElseThrow();
    }

    /** PAID when nothing is owed any more, else back to ISSUED (an upward adjustment of a paid invoice). */
    void settle(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = store.invoice(tenantId, invoiceId).orElseThrow();
        if (!Set.of("ISSUED", "SENT", "PAID").contains(i.status())) {
            return;
        }
        boolean paid = i.balance().signum() <= 0;
        if (paid && !"PAID".equals(i.status())) {
            store.setStatus(tenantId, invoiceId, "PAID");
            outbox.publish(new InvoiceStatusChanged(tenantId, invoiceId, i.kind(), "PAID", clock.today()));
        } else if (!paid && "PAID".equals(i.status())) {
            store.setStatus(tenantId, invoiceId, "ISSUED");
        }
    }

    // ------------------------------------------------------------------------------------------------ reads

    @PlatformTransactional(readOnly = true)
    public List<InvoiceRow> list(UUID tenantId, String status, Integer limit) {
        return store.list(tenantId, status, limit == null ? 200 : Math.min(Math.max(limit, 1), 1000));
    }

    @PlatformTransactional(readOnly = true)
    public InvoiceView get(UUID tenantId, UUID invoiceId) {
        return view(tenantId, invoiceId);
    }

    private InvoiceView view(UUID tenantId, UUID invoiceId) {
        InvoiceRow i = store.invoice(tenantId, invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        return new InvoiceView(i, i.balance(), store.lines(tenantId, invoiceId));
    }

    /** The bound tenant's issued invoices (Tenant Owner, under RLS). */
    @SaasTransactional(readOnly = true)
    public List<InvoiceRow> own() {
        return store.own(500);
    }

    @SaasTransactional(readOnly = true)
    public InvoiceView ownInvoice(UUID invoiceId) {
        InvoiceRow i = store.ownInvoice(invoiceId).orElseThrow(() -> ApiException.notFound("invoice", invoiceId));
        return new InvoiceView(i, i.balance(), store.ownLines(invoiceId));
    }
}
