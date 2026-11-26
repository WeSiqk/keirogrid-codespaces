package com.keirogrid.platform.web;

import com.keirogrid.platform.security.SecurityConfiguration;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({FoundationController.class, PublicPageController.class, SafeErrorController.class})
@Import({SecurityConfiguration.class, RequestBoundaryFilter.class})
class HttpSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired FilterChainProxy security;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    com.keirogrid.identity.service.IdentitySessionService sessions;

    @ParameterizedTest
    @ValueSource(strings = {"/", "/status", "/features", "/security", "/pricing", "/docs", "/faq", "/contacts", "/privacy", "/terms"})
    void publicNavigationKeepsAuthenticatedHeader(String path) throws Exception {
        var user = new com.keirogrid.identity.service.IdentityService.User(
                java.util.UUID.randomUUID(), "navigation@example.com", "Navigation test", "redacted",
                "USER", "ACTIVE", 1L, false);
        org.mockito.Mockito.when(sessions.current(org.mockito.ArgumentMatchers.any())).thenReturn(user);
        var html = mvc.perform(get(path)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html.substring(html.indexOf("<header"), html.indexOf("</header>")))
                .contains("href=\"/app\"")
                .doesNotContain("href=\"/auth/login\"", "href=\"/auth/register\"");
    }

    @Test
    void publicPageRemainsAvailableWhenOptionalIdentityLookupIsUnavailable() throws Exception {
        org.mockito.Mockito.when(sessions.current(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("Identity unavailable"));
        mvc.perform(get("/faq")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("href=\"/auth/login\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("href=\"/app\""))));
    }

    @Test
    void publicPageHasSecurityHeadersAndIntegratedDesign() throws Exception {
        mvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("grid-motion.css")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Только DEMO"))))
                .andExpect(header().string("Content-Security-Policy", SecurityConfiguration.CSP))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().exists("Permissions-Policy"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app", "/app/stores", "/app/invoices", "/admin", "/app/support", "/app/support/new",
            "/admin/support", "/app/support/00000000-0000-0000-0000-000000000001", "/admin/support/00000000-0000-0000-0000-000000000001", "/api/v1/invoices",
            "/internal/processing/v1/events", "/actuator/health", "/actuator/env", "/unknown", "/error"})
    void closedAndUnknownRoutesDenyBothGuestsAndInjectedRoles(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isForbidden());
        mvc.perform(get(path).with(user("test").roles("ADMIN", "USER"))).andExpect(status().isForbidden());
        mvc.perform(post(path).with(csrf()).with(user("test").roles("ADMIN"))).andExpect(status().isForbidden());
    }

    @Test
    void onlyDedicatedManagementPortCanExposeMinimalHealth() throws Exception {
        mvc.perform(get("/actuator/env").with(request -> { request.setLocalPort(8081); return request; }))
                .andExpect(status().isForbidden());
        mvc.perform(get("/actuator/health")).andExpect(status().isForbidden());
    }

    @Test
    void csrfFilterRemainsEnabledAndBrowserMutationsAreDenied() throws Exception {
        assertThat(security.getFilterChains().getFirst().getFilters()).anyMatch(CsrfFilter.class::isInstance);
        mvc.perform(post("/auth/login")).andExpect(status().isForbidden());
        mvc.perform(post("/auth/login").with(csrf().useInvalidToken())).andExpect(status().isForbidden());
        mvc.perform(get("/logout")).andExpect(status().isForbidden());
    }

    @Test
    void productionCsrfFilterRejectsMissingTokenAndAcceptsMatchingCookieAndFormToken() throws Exception {
        var csrfFilter = security.getFilterChains().getFirst().getFilters().stream()
                .filter(CsrfFilter.class::isInstance).map(CsrfFilter.class::cast).findFirst().orElseThrow();
        var missingToken = new org.springframework.mock.web.MockHttpServletRequest("POST", "/app");
        var rejected = new org.springframework.mock.web.MockHttpServletResponse();
        var reachedNextFilter = new java.util.concurrent.atomic.AtomicBoolean(false);
        csrfFilter.doFilter(missingToken, rejected, (request, response) -> reachedNextFilter.set(true));
        assertThat(rejected.getStatus()).isEqualTo(403);
        assertThat(reachedNextFilter).isFalse();

        var token = (org.springframework.security.web.csrf.CsrfToken)
                missingToken.getAttribute(org.springframework.security.web.csrf.CsrfToken.class.getName());
        var cookie = rejected.getCookie("__Host-keirogrid-csrf");
        assertThat(cookie).isNotNull();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getDomain()).isNull();
        var valid = new org.springframework.mock.web.MockHttpServletRequest("POST", "/app");
        valid.setCookies(cookie);
        valid.addParameter(token.getParameterName(), token.getToken());
        csrfFilter.doFilter(valid, new org.springframework.mock.web.MockHttpServletResponse(),
                (request, response) -> reachedNextFilter.set(true));
        assertThat(reachedNextFilter).isTrue();
    }

    @Test
    void rejectsOversizedRequestBeforeApplication() throws Exception {
        mvc.perform(post("/auth/register").content(new byte[65537])).andExpect(status().isPayloadTooLarge());
    }

    @Test
    void requestIdIsGeneratedLocallyAndUntrustedHeaderIsIgnored() throws Exception {
        String id = mvc.perform(get("/").header("X-Request-ID", "untrusted"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("X-Request-ID");
        assertThatCode(() -> java.util.UUID.fromString(id)).doesNotThrowAnyException();
        assertThat(id).isNotEqualTo("untrusted");
        assertThat(org.slf4j.MDC.get("requestId")).isNull();
    }

    @Test
    void safeErrorDispatchDoesNotReflectExceptionOrRequestPath() throws Exception {
        mvc.perform(get("/error").with(request -> { request.setDispatcherType(DispatcherType.ERROR); return request; })
                        .requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 503)
                        .requestAttr(RequestDispatcher.ERROR_MESSAGE, "secret-token-sql-password")
                        .requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/auth/reset?token=secret"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Сервис временно недоступен")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret"))));
    }

    @Test
    void externalResourcesAreNotNeeded() throws Exception {
        mvc.perform(get("/css/site.css")).andExpect(status().isOk());
        mvc.perform(get("/css/public.css")).andExpect(status().isOk());
        mvc.perform(get("/css/experience.css")).andExpect(status().isOk());
        mvc.perform(get("/js/public.js")).andExpect(status().isOk());
        mvc.perform(get("/css/grid-motion.css")).andExpect(status().isOk());
        mvc.perform(get("/js/grid-motion.js")).andExpect(status().isOk());
        mvc.perform(get("/css/page-transitions.css")).andExpect(status().isOk());
        mvc.perform(get("/js/page-transitions.js")).andExpect(status().isOk());
        mvc.perform(get("/images/keiro-mark.svg")).andExpect(status().isOk())
                .andExpect(content().contentType("image/svg+xml"));
        mvc.perform(head("/images/keiro-mark.svg")).andExpect(status().isOk());
        mvc.perform(get("/images/unknown.svg")).andExpect(status().isForbidden());
        mvc.perform(get("/status")).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/status", "/features", "/security", "/pricing", "/docs", "/faq", "/contacts", "/privacy", "/terms"})
    void publicPagesRenderWithoutMissingTranslationsOrInlineScripts(String path) throws Exception {
        var result = mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", SecurityConfiguration.CSP))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"main-content\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("??"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.matchesPattern("(?is).*<script\\b(?![^>]*\\bsrc=)[^>]*>.*"))))
                .andReturn();
        if (Boolean.getBoolean("keirogrid.exportPreview")) {
            var output = java.nio.file.Path.of(".tools/ui-preview");
            java.nio.file.Files.createDirectories(output.resolve("css"));
            java.nio.file.Files.writeString(output.resolve(path.equals("/") ? "index.html" : path.substring(1) + ".html"),
                    result.getResponse().getContentAsString(), java.nio.charset.StandardCharsets.UTF_8);
            for (String css : new String[] {"site.css", "public.css", "experience.css"}) {
                java.nio.file.Files.copy(java.nio.file.Path.of("src/main/resources/static/css", css), output.resolve("css").resolve(css),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            java.nio.file.Files.createDirectories(output.resolve("js"));
            java.nio.file.Files.copy(java.nio.file.Path.of("src/main/resources/static/js/public.js"), output.resolve("js/public.js"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
