package com.keirogrid.identity.web;

import com.keirogrid.identity.service.IdentitySessionService;
import com.keirogrid.identity.service.IdentityService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

public final class IdentityAuthenticationFilter extends OncePerRequestFilter {
    private static final Set<String> PUBLIC_PAGES = Set.of(
            "/", "/status", "/features", "/security", "/pricing", "/docs", "/faq", "/contacts", "/privacy", "/terms",
            "/auth/login", "/auth/register", "/auth/reset");
    private final IdentitySessionService sessions;
    public IdentityAuthenticationFilter(IdentitySessionService sessions) { this.sessions = sessions; }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/app") && !request.getRequestURI().startsWith("/admin")
                && !isPublicPage(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        IdentityService.User user;
        try {
            user = sessions.current(request);
        } catch (DataAccessException | TransactionException ex) {
            // Public content remains available during an identity infrastructure outage.
            // Protected routes must still fail closed; never trust a cached user from the browser.
            if (!isPublicPage(request)) throw ex;
            user = null;
            // MVC also reads the session while rendering and publishing request events.
            // Avoid retrying an unavailable store; do not create a local fallback session.
            request = new jakarta.servlet.http.HttpServletRequestWrapper(request) {
                @Override
                public jakarta.servlet.http.HttpSession getSession(boolean create) {
                    if (create) throw ex;
                    return null;
                }
                @Override
                public jakarta.servlet.http.HttpSession getSession() { throw ex; }
                @Override
                public boolean isRequestedSessionIdValid() { return false; }
            };
        }
        if (user != null) {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new UsernamePasswordAuthenticationToken(user.id().toString(), null,
                    List.of(new SimpleGrantedAuthority("ROLE_" + user.role()))));
            SecurityContextHolder.setContext(context);
            request.setAttribute("currentUser", user);
        }
        chain.doFilter(request, response);
    }

    private static boolean isPublicPage(HttpServletRequest request) {
        return (request.getMethod().equals("GET") || request.getMethod().equals("HEAD"))
                && PUBLIC_PAGES.contains(request.getRequestURI());
    }
}
