package dev.nightshift.app.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Keeps other websites from controlling jobs.
 *
 * <p>The API has no login. Without this filter, any page that an operator has open could send a form to
 * {@code localhost} and stop a running job. Browsers tell where a request comes from, and scripts do not send these
 * headers.
 *
 * <p>Browsers send {@code Sec-Fetch-Site} only to addresses they trust, which are HTTPS and the local computer. When the
 * API is opened to a network over plain HTTP, {@code Origin} takes its place.
 *
 * <p>There is no filter when the application runs a single job from the command line, because nobody listens then.
 */
@Component
@ConditionalOnWebApplication
class CrossSiteRequestFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(CrossSiteRequestFilter.class);

    private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS");
    private static final Set<String> FOREIGN = Set.of("cross-site", "same-site");

    private final HandlerExceptionResolver errors;

    /** @param errors answers in the same form as the controllers do, which filters are not part of */
    CrossSiteRequestFilter(@Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!READING.contains(request.getMethod()) && comesFromAnotherSite(request)) {
            log.warn("Refused a request to change something that was sent by another website");
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.FORBIDDEN, "Requests from other websites are not allowed");
            errors.resolveException(
                    request, response, null, new ErrorResponseException(HttpStatus.FORBIDDEN, problem, null));
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean comesFromAnotherSite(HttpServletRequest request) {
        String site = request.getHeader("Sec-Fetch-Site");
        if (site != null) {
            return FOREIGN.contains(site);
        }
        String origin = request.getHeader("Origin");
        return origin != null && !origin.replaceFirst("^https?://", "").equalsIgnoreCase(request.getHeader("Host"));
    }
}
