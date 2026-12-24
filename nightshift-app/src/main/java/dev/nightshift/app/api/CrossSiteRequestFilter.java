package dev.nightshift.app.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Keeps other websites from controlling jobs.
 *
 * <p>The API has no login. Without this filter, any page that an operator has open could send a form to
 * {@code localhost} and stop a running job. Browsers tell where a request comes from, and scripts do not send the header.
 */
@Component
class CrossSiteRequestFilter extends OncePerRequestFilter {

    private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> FOREIGN = Set.of("cross-site", "same-site");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Sec-Fetch-Site");
        if (!READING.contains(request.getMethod()) && origin != null && FOREIGN.contains(origin)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Requests from other websites are not allowed");
            return;
        }
        chain.doFilter(request, response);
    }
}
