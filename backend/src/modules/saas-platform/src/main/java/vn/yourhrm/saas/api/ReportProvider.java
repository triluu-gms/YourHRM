package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.ScopePredicate;

/**
 * SPI of the report catalogue (BR-SAAS-046, US-SAAS-046): a module registers its standard reports and list exports
 * and runs their query. Implemented by the modules (Core, People, T&A, Payroll), found by SaaS as Spring beans, so SaaS
 * never depends on a module.
 *
 * <p>Contract: {@link #run} streams the rows of one report to the sink in the column order of the definition,
 * reading only rows inside {@link Query#scope()} (Core's scope predicate of the report permission, already resolved
 * for the caller) and in the module's own transaction. The framework masks the {@code PII} / {@code PAY} columns by
 * {@link Query#maskLevel()}, limits the row count, writes the file and audits the export; a provider may also apply
 * the level in its own masking views. Throwing {@link ReportLimitReached} out of the sink is how the framework stops a
 * preview or an over-limit export: providers must let it propagate.
 */
public interface ReportProvider {

    /** Owner module, e.g. {@code hr}. */
    String module();

    List<ReportDefinition> reports();

    /** Streams the rows of {@code query.report()}. */
    void run(Query query, RowSink sink);

    /**
     * One run of a report.
     *
     * @param parameters converted parameter values by name (see {@link ReportDefinition.ParamType}); absent = null
     * @param asOf       the business date of the report (parameter {@code asOf} when declared, else today)
     * @param scope      the caller's data scope of the report permission on {@code asOf}
     * @param maskLevel  the caller's field-mask level of the report permission
     */
    record Query(ReportDefinition report, Map<String, Object> parameters, LocalDate asOf, ScopePredicate scope,
            MaskLevel maskLevel) {

        public Object param(String name) {
            return parameters.get(name);
        }
    }

    /** Receives the rows; the values are in the definition's column order. */
    @FunctionalInterface
    interface RowSink {

        void row(Object... values);
    }
}
