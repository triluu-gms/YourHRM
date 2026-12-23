package vn.yourhrm.core.internal.web;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.ExchangeRates.Rate;
import vn.yourhrm.core.internal.application.ExchangeRateService;
import vn.yourhrm.core.internal.application.ExchangeRateService.RateInput;
import vn.yourhrm.core.internal.application.ExchangeRateService.RateView;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Exchange-rate table (BR-CORE-088): list, as-of lookup (P-26), the tenant's own rates (manual entry; Excel import
 * through the import engine, type {@code CORE_EXCHANGE_RATE}). Rates are tenant-wide master data.
 */
@RestController
@RequestMapping("/api/v1/core/exchange-rates")
class ExchangeRateController {

    record RateUpdate(BigDecimal rate, String source, String note) {
    }

    private final ExchangeRateService rates;

    ExchangeRateController(ExchangeRateService rates) {
        this.rates = rates;
    }

    @GetMapping
    @RequiresPermission(value = CorePermissions.EXCHANGE_RATE_VIEW, tenantWide = true)
    public List<RateView> list(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String rateType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) Boolean tenantOnly, @RequestParam(defaultValue = "200") int limit) {
        return rates.list(from, to, rateType, dateFrom, dateTo, tenantOnly, limit);
    }

    /** The rate in effect on {@code date} (latest rate date on or before it; the tenant's own rate wins that day). */
    @GetMapping("/as-of")
    @RequiresPermission(value = CorePermissions.EXCHANGE_RATE_VIEW, tenantWide = true)
    public Rate asOf(@RequestParam String from, @RequestParam(defaultValue = "VND") String to,
            @RequestParam(required = false) String rateType,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Integer maxAgeDays) {
        return rates.requireAsOf(from, to, rateType, date, maxAgeDays);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(value = CorePermissions.EXCHANGE_RATE_UPDATE, tenantWide = true)
    public RateView create(@RequestBody RateInput body) {
        return rates.create(body);
    }

    @PutMapping("/{id}")
    @RequiresPermission(value = CorePermissions.EXCHANGE_RATE_UPDATE, tenantWide = true)
    public RateView update(@PathVariable UUID id, @RequestBody RateUpdate body) {
        return rates.update(id, body.rate(), body.source(), body.note());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(value = CorePermissions.EXCHANGE_RATE_UPDATE, tenantWide = true)
    public void delete(@PathVariable UUID id) {
        rates.delete(id);
    }
}
