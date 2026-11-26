package com.keirogrid.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestBoundaryFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = UUID.randomUUID().toString();
        request.setAttribute("requestId", requestId);
        response.setHeader("X-Request-ID", requestId);
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        try (var ignored = MDC.putCloseable("requestId", requestId)) {
            if (request.getContentLengthLong() > 65536) {
                response.sendError(413);
                return;
            }
            if (request.getRequestURI().length() > 4096) {
                response.sendError(414);
                return;
            }
            chain.doFilter(request, response);
        } catch (org.springframework.dao.DataAccessException ex) {
            // No exception message/URI: either may contain a secret or infrastructure address.
            if (!response.isCommitted()) {
                response.resetBuffer();
                response.sendError(503);
            }
        }
    }
}
