package vn.yourhrm.saas.internal.application.analytics;

import java.util.List;
import java.util.Map;
import vn.yourhrm.saas.api.ReportDefinition.Column;

/**
 * Where the designer, dashboards and analytics read their rows (D-dev4-12): today the OLTP report catalogue through
 * {@code ReportProvider} (data scope and masking of the viewer already applied); the reporting store of BR-047 can
 * replace it behind this interface.
 */
public interface DatasetSource {

    /** Rows of one dataset; cells the viewer may not see are masked. */
    record Dataset(String code, List<Column> columns, List<List<Object>> rows, String maskLevel, boolean truncated) {

        public List<String> keys() {
            return columns.stream().map(Column::key).toList();
        }
    }

    Dataset read(String code, Map<String, Object> parameters);
}
