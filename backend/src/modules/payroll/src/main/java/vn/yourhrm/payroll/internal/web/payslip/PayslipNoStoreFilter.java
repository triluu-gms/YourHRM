package vn.yourhrm.payroll.internal.web.payslip;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Every payslip response (ESS and HR, {@code /api/v1/payroll/payslips/**}) is {@code Cache-Control: no-store}
 * (BR-SAAS-077, SAAS-P2C-12): no browser, proxy or service-worker cache may keep a payslip, its list or its PDF link.
 * Set before the handler runs, so error answers carry it too and Spring Security's default cache headers (written only
 * when none is present) do not replace it.
 */
@Component
class PayslipNoStoreFilter extends OncePerRequestFilter {

    static final String PREFIX = "/api/v1/payroll/payslips";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        String path = context == null || context.isEmpty() ? uri : uri.substring(context.length());
        return !(path.equals(PREFIX) || path.startsWith(PREFIX + "/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        chain.doFilter(request, response);
    }
}
