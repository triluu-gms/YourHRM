-- saas: row audit on report designs and dashboards (BR-SAAS-049/050). Core location: audit.* does not exist when the
-- saas location runs (as V202701021205).
SET lock_timeout = '3s';
SET statement_timeout = '60s';

CALL audit.attach_row_audit('saas.report_design'::regclass);
CALL audit.attach_row_audit('saas.dashboard'::regclass);
