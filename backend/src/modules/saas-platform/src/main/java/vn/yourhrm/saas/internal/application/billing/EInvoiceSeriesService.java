package vn.yourhrm.saas.internal.application.billing;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.billing.EInvoiceSeriesStore;
import vn.yourhrm.saas.internal.infra.billing.EInvoiceSeriesStore.SeriesRow;
import vn.yourhrm.saas.internal.domain.billing.SignupRules;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/** Template / series of the vendor's e-invoices per seller and year (D-dev1-10 [verify-legal]). */
@Service
public class EInvoiceSeriesService {

    private final EInvoiceSeriesStore store;
    private final PlatformAudit audit;

    public EInvoiceSeriesService(EInvoiceSeriesStore store, PlatformAudit audit) {
        this.store = store;
        this.audit = audit;
    }

    @PlatformTransactional(readOnly = true)
    public List<SeriesRow> list() {
        return store.list();
    }

    @PlatformTransactional
    public List<SeriesRow> save(SeriesRow in) {
        if (in == null || !SignupRules.taxCodeFormat(in.sellerTaxCode() == null ? null : in.sellerTaxCode().strip())
                || in.year() < 2020 || in.year() > 2100 || in.templateNo() == null
                || !in.templateNo().strip().matches("^[0-9]{1,2}$") || in.series() == null) {
            throw ApiException.unprocessable("invalid-einvoice-series",
                    "sellerTaxCode (MST), year, templateNo (1-2 digits) and series are required");
        }
        String series = in.series().strip().toUpperCase(Locale.ROOT);
        String yy = String.valueOf(in.year()).substring(2);
        // the series carries the year's last two digits (e.g. C26TYH) [verify-legal]
        if (!series.matches("^[A-Z0-9]{4,8}$") || !series.substring(1, 3).equals(yy)) {
            throw ApiException.unprocessable("invalid-einvoice-series",
                    "The series is 4-8 of A-Z 0-9 and carries the year's last two digits after its first letter");
        }
        store.save(new SeriesRow(null, in.sellerTaxCode().strip(), in.year(), in.templateNo().strip(), series,
                in.withTaxAuthorityCode(), in.provider(), true), PlatformContext.operatorId());
        audit.record("EINVOICE_SERIES_SAVED", null, Map.of("seller", in.sellerTaxCode().strip(), "year", in.year(),
                "series", in.templateNo().strip() + series));
        return store.list();
    }
}
