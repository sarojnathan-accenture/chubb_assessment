package com.acme.insurance.claims.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestLoggingFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLoggingFilter.class);
    private static final String CORRELATION_HEADER = "X-Correlation-ID";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        UUID correlationId = parseCorrelationId(request.getHeader(CORRELATION_HEADER));
        long startNanos = System.nanoTime();
        MDC.put("correlationId", correlationId.toString());
        response.setHeader(CORRELATION_HEADER, correlationId.toString());
        try {
            filterChain.doFilter(request, response);
        } finally {
            log.info("HTTP request method={} path={} status={} durationMs={} correlationId={}",
                    request.getMethod(), request.getRequestURI(), response.getStatus(),
                    (System.nanoTime() - startNanos) / 1_000_000, correlationId);
            MDC.remove("correlationId");
        }
    }

    private UUID parseCorrelationId(String supplied) {
        if (supplied != null && supplied.length() <= 36) {
            try {
                return UUID.fromString(supplied);
            } catch (IllegalArgumentException ignored) {
                log.debug("Ignoring invalid correlation ID header");
            }
        }
        return UUID.randomUUID();
    }
}
