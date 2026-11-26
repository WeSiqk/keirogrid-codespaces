package com.keirogrid.platform.web;

import com.keirogrid.admin.*;
import com.keirogrid.identity.service.*;
import com.keirogrid.identity.web.*;
import com.keirogrid.invoice.*;
import com.keirogrid.merchant.*;
import com.keirogrid.platform.security.SecurityConfiguration;
import com.keirogrid.support.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({IdentityController.class, MerchantController.class, InvoiceController.class,
        AdminController.class, SupportController.class})
@Import({SecurityConfiguration.class, RequestBoundaryFilter.class})
class GridMotionRenderingTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000067");
    private static final String UNTRUSTED = "<img src=x onerror=alert(1)>";
    private static final OffsetDateTime NOW = OffsetDateTime.parse("2026-11-20T12:00:00Z");
    @Autowired MockMvc mvc;
    @MockitoBean IdentityService identity;
    @MockitoBean IdentitySessionService sessions;
    @MockitoBean ClientAddress addresses;
    @MockitoBean MfaService mfa;
    @MockitoBean InvoiceService invoices;
    @MockitoBean PublicCheckoutService checkout;
    @MockitoBean MerchantService merchants;
    @MockitoBean AdminService admin;
    @MockitoBean SupportService support;

    @BeforeEach void fixtures() {
        when(merchants.profile(ID)).thenReturn(new MerchantService.Profile(ID, "Nord Studio", "", "test@example.invalid",
                "ru", "Europe/Minsk", "ACTIVE", 1));
        var store = new MerchantService.Store(ID, "Nord Studio", UNTRUSTED, "https://example.invalid", "test@example.invalid", "ACTIVE", 1);
        when(merchants.stores(ID)).thenReturn(List.of(store));
        when(merchants.store(ID, ID)).thenReturn(store);
        when(invoices.list(eq(ID), isNull(), eq(""), eq(""), eq(""), eq(""), eq("created-desc"), eq(0), anyInt()))
                .thenReturn(new InvoiceService.Page(List.of(new InvoiceService.Summary(ID, "ORDER-67", "Nord Studio",
                        new BigDecimal("67.000000"), "OPEN", NOW, NOW.plusHours(1))), 1, BigDecimal.ZERO,
                        List.of(new InvoiceService.StatusCount("OPEN", 1)), 0, 20, "Europe/Minsk"));
        when(invoices.capabilities()).thenReturn(new ProcessingGateway.Capabilities("DEMO", "DEMO_USDT", true));
        when(invoices.get(ID, ID)).thenReturn(new ProcessingGateway.Invoice(ID, ID, "Nord Studio", "ORDER-67", "Заказ", UNTRUSTED,
                new BigDecimal("67.000000"), "OPEN", NOW.toInstant(), NOW.plusHours(1).toInstant(), 1,
                "/pay/preview-fixture", List.of(new ProcessingGateway.Event("CREATED", null, "OPEN", NOW.toInstant()))));
        when(checkout.get(eq("preview-fixture"), any())).thenReturn(new PublicCheckoutService.Checkout("Nord Studio", "Заказ", UNTRUSTED,
                "67.000000", "DEMO_USDT", "DEMO", "OPEN", NOW.plusHours(1).toInstant().toString(), NOW.toInstant().toString()));
        var ticket = new SupportService.Ticket(ID, "Клиент", UNTRUSTED, SupportService.Category.COMPLAINT,
                SupportService.Status.OPEN, 1, NOW, NOW);
        when(support.list(eq(ID), anyBoolean(), eq(""), eq(0))).thenReturn(new SupportService.TicketPage(List.of(ticket), 0, false));
        when(support.thread(eq(ID), anyBoolean(), eq(ID), any())).thenReturn(new SupportService.ThreadView(ticket,
                List.of(new SupportService.Message(ID, false, UNTRUSTED, NOW))));
        var user = new AdminService.UserView(ID, "test@example.invalid", UNTRUSTED, "USER", "ACTIVE", false, 1, NOW);
        when(admin.overview(ID)).thenReturn(new AdminService.Overview(1, 1, 1, 0, 0, 0, 1));
        when(admin.users(ID, "", 0)).thenReturn(List.of(user));
        when(admin.details(eq(ID), eq(ID), any())).thenReturn(new AdminService.UserDetails(user, List.of(), List.of()));
        when(admin.audit(ID, 0)).thenReturn(List.of(new AdminService.AuditView(NOW, ID, "LOGIN", "USER", ID, "SUCCESS", UNTRUSTED, ID)));
        when(admin.stores(eq(ID), eq(0), any())).thenReturn(List.of(new AdminService.StoreView(ID, "Nord Studio", "ACTIVE", NOW)));
        when(admin.jobs(ID)).thenReturn(List.of(new AdminService.JobView(ID, "DEMO", "FAILED", 1, NOW, UNTRUSTED)));
    }

    private void signIn(String role) {
        when(sessions.current(any())).thenReturn(new IdentityService.User(ID, "test@example.invalid", UNTRUSTED,
                "redacted", role, "ACTIVE", 1, role.equals("ADMIN")));
    }

    private String render(String path) throws Exception {
        String html = mvc.perform(get(path)).andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", SecurityConfiguration.CSP))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("grid-motion.css", "grid-motion.js", "page-transitions.css", "page-transitions.js")
                .doesNotContain(UNTRUSTED, "??", "DEMO_USDT", "Только DEMO", "учебн");
        if (Boolean.getBoolean("keirogrid.exportPreview")) {
            Path file = Path.of(".tools/gridmotion-rendered", path.substring(1) + ".html");
            Files.createDirectories(file.getParent());
            Files.writeString(file, html);
        }
        return html;
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app", "/app/profile", "/app/stores", "/app/stores/new", "/app/invoices",
            "/app/invoices/new", "/app/integration", "/app/support", "/app/support/new",
            "/app/stores/00000000-0000-0000-0000-000000000067", "/app/stores/00000000-0000-0000-0000-000000000067/edit",
            "/app/invoices/00000000-0000-0000-0000-000000000067", "/app/support/00000000-0000-0000-0000-000000000067"})
    void clientPagesRenderWithEscapingAndCsrf(String path) throws Exception {
        signIn("USER");
        assertThat(render(path)).contains("name=\"_csrf\"", "action=\"/auth/logout\"", "href=\"/app/support\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin", "/admin/users", "/admin/audit", "/admin/jobs", "/admin/stores", "/admin/support",
            "/admin/users/00000000-0000-0000-0000-000000000067", "/admin/support/00000000-0000-0000-0000-000000000067"})
    void adminPagesKeepAdministrationSeparateFromClientActions(String path) throws Exception {
        signIn("ADMIN");
        assertThat(render(path)).contains("href=\"/admin/support\"", "name=\"_csrf\"")
                .doesNotContain("href=\"/app/invoices/new\"", "href=\"/app/stores/new\"", "href=\"/app/profile\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/auth/login", "/auth/register", "/auth/reset"})
    void publicAuthenticationFormsHaveCsrf(String path) throws Exception {
        assertThat(render(path)).contains("name=\"_csrf\"", "name=\"email\"");
    }

    @Test void checkoutRendersAmountAndEscapesDescription() throws Exception {
        assertThat(render("/pay/preview-fixture")).contains("67.000000", "&lt;img", "id=\"checkout\"").doesNotContain("€", "DEMO");
    }

    @Test void emptyDashboardRendersWithoutInventingInvoices() throws Exception {
        signIn("USER");
        when(invoices.list(eq(ID), isNull(), eq(""), eq(""), eq(""), eq(""), eq("created-desc"), eq(0), eq(5)))
                .thenReturn(new InvoiceService.Page(List.of(), 0, BigDecimal.ZERO, List.of(), 0, 5, "Europe/Minsk"));
        assertThat(render("/app")).contains("Счетов пока нет", "&lt;img").doesNotContain("ORDER-67");
    }
}
