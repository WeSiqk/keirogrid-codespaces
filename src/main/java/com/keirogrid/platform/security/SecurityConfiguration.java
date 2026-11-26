package com.keirogrid.platform.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfiguration {
    public static final String CSP = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; "
            + "base-uri 'none'; frame-ancestors 'none'; form-action 'self'";

    @Bean
    SecurityFilterChain browserSecurity(HttpSecurity http, org.springframework.core.env.Environment environment,
            org.springframework.beans.factory.ObjectProvider<com.keirogrid.identity.service.IdentitySessionService> sessions) throws Exception {
        // A cookie-backed CSRF token avoids serializing Security framework objects to Redis.
        // HttpOnly stays true: future form templates receive the request attribute server-side.
        var csrf = new CookieCsrfTokenRepository();
        csrf.setCookieName("__Host-keirogrid-csrf");
        csrf.setCookieCustomizer(cookie -> cookie.secure(true).httpOnly(true).sameSite("Lax").path("/"));
        http.authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(request -> request.getLocalPort() == environment.getProperty(
                                "local.management.port", Integer.class,
                                environment.getProperty("management.server.port", Integer.class, 8081))
                                && HttpMethod.GET.matches(request.getMethod())
                                && (request.getRequestURI().equals("/actuator/health")
                                || request.getRequestURI().equals("/actuator/health/liveness")
                                || request.getRequestURI().equals("/actuator/health/readiness")
                                || request.getRequestURI().equals("/actuator/metrics")
                                || request.getRequestURI().startsWith("/actuator/metrics/"))).permitAll()
                        .requestMatchers(HttpMethod.GET, "/", "/status", "/features", "/security", "/pricing",
                                "/docs", "/faq", "/contacts", "/privacy", "/terms", "/css/**", "/js/**", "/images/keiro-mark.svg").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/", "/status", "/features", "/security", "/pricing",
                                "/docs", "/faq", "/contacts", "/privacy", "/terms", "/css/**", "/js/**", "/images/keiro-mark.svg").permitAll()
                        .requestMatchers(HttpMethod.GET, "/pay/{token}", "/pay/{token}/status").permitAll()
                        .requestMatchers(HttpMethod.GET, "/auth/register", "/auth/reset", "/auth/login",
                                "/auth/register/complete", "/auth/reset/complete", "/auth/mfa", "/auth/mfa/setup",
                                "/auth/email/confirm-old", "/auth/email/confirm-new").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/reset", "/auth/login",
                                "/auth/register/complete", "/auth/reset/complete", "/auth/logout", "/auth/mfa",
                                "/auth/mfa/setup", "/auth/mfa/setup/confirm", "/auth/email/confirm-old", "/auth/email/confirm-new").permitAll()
                        .requestMatchers(HttpMethod.GET, "/app", "/app/security", "/app/security/sessions", "/app/security/mfa", "/app/security/email")
                                .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                                        context.getRequest().getAttribute("currentUser") != null))
                        .requestMatchers(HttpMethod.GET, "/app/merchant", "/app/support", "/app/support/new", "/app/support/{id}",
                                "/app/invoices", "/app/invoices/new", "/app/invoices/{id}", "/app/integration",
                                "/app/profile", "/app/stores", "/app/stores/new", "/app/stores/{id}", "/app/stores/{id}/edit").access((authentication, context) ->
                                new org.springframework.security.authorization.AuthorizationDecision(
                                        isClient(context.getRequest())))
                        .requestMatchers(HttpMethod.POST, "/app/security/password", "/app/security/sessions/revoke", "/app/security/sessions/revoke-others",
                                "/app/security/mfa/setup", "/app/security/mfa/confirm", "/app/security/mfa/recovery", "/app/security/mfa/disable", "/app/security/email")
                                .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                                        context.getRequest().getAttribute("currentUser") != null))
                        .requestMatchers(HttpMethod.POST, "/app/support", "/app/support/{id}/messages",
                                "/app/invoices", "/app/invoices/{id}/cancel", "/app/invoices/{id}/simulate",
                                "/app/profile", "/app/stores", "/app/stores/{id}", "/app/stores/{id}/status")
                                .access((authentication, context) -> new org.springframework.security.authorization.AuthorizationDecision(
                                        isClient(context.getRequest())))
                        .requestMatchers(HttpMethod.GET,"/admin","/admin/users","/admin/users/{id}","/admin/audit","/admin/jobs","/admin/stores","/admin/system",
                                "/admin/support", "/admin/support/{id}")
                                .access((authentication,context)->new org.springframework.security.authorization.AuthorizationDecision(isAdmin(context.getRequest())))
                        .requestMatchers(HttpMethod.POST,"/admin/users/{id}/status","/admin/jobs/{id}/retry",
                                "/admin/support/{id}/messages", "/admin/support/{id}/status")
                                .access((authentication,context)->new org.springframework.security.authorization.AuthorizationDecision(isAdmin(context.getRequest())))
                        .anyRequest().denyAll())
                .securityContext(context -> context.securityContextRepository(
                        new org.springframework.security.web.context.NullSecurityContextRepository()))
                .csrf(config -> config.csrfTokenRepository(csrf))
                .requestCache(cache -> cache.disable())
                .formLogin(login -> login.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CSP))
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER))
                        .permissionsPolicyHeader(policy -> policy.policy("camera=(), microphone=(), geolocation=()"))
                        // Enabled at the proxy after public TLS verification, not on localhost.
                        .httpStrictTransportSecurity(hsts -> hsts.disable()))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> response.sendError(403))
                        .accessDeniedHandler((request, response, exception) -> response.sendError(403)));
        var identitySessions = sessions.getIfAvailable();
        if (identitySessions != null) http.addFilterBefore(
                new com.keirogrid.identity.web.IdentityAuthenticationFilter(identitySessions),
                org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new Argon2PasswordEncoder(16, 32, 1, 19456, 2);
    }

    private static boolean isAdmin(jakarta.servlet.http.HttpServletRequest request) {
        return request.getAttribute("currentUser") instanceof com.keirogrid.identity.service.IdentityService.User user
                && user.role().equals("ADMIN") && user.mfa() && user.status().equals("ACTIVE");
    }

    private static boolean isClient(jakarta.servlet.http.HttpServletRequest request) {
        return request.getAttribute("currentUser") instanceof com.keirogrid.identity.service.IdentityService.User user
                && user.role().equals("USER") && user.status().equals("ACTIVE");
    }

    @Bean
    UserDetailsService noBootstrapUsers() {
        // Prevent Boot from generating a default user/password before identity is implemented.
        return username -> { throw new UsernameNotFoundException("Authentication is not yet available"); };
    }

    @Bean
    DefaultCookieSerializer cookieSerializer() {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieName("__Host-keirogrid-session");
        cookie.setCookiePath("/");
        cookie.setUseSecureCookie(true);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Lax");
        return cookie;
    }

    @Bean
    RedisSerializer<Object> springSessionDefaultRedisSerializer() {
        return new SessionValueSerializer();
    }
}
