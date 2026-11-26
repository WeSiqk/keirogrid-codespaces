package com.keirogrid.identity.web;

import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.service.IdentitySessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class IdentityController {
    private final IdentityService identity;
    private final IdentitySessionService sessions;
    private final ClientAddress addresses;
    private final com.keirogrid.identity.service.MfaService mfa;
    private final com.keirogrid.invoice.InvoiceService invoices;

    public IdentityController(IdentityService identity, IdentitySessionService sessions, ClientAddress addresses,
            com.keirogrid.identity.service.MfaService mfa,com.keirogrid.invoice.InvoiceService invoices) {
        this.identity = identity;
        this.sessions = sessions;
        this.addresses = addresses;
        this.mfa=mfa;
        this.invoices=invoices;
    }

    @GetMapping({"/auth/register", "/auth/reset", "/auth/login"})
    String form(HttpServletRequest request, Model model) {
        String kind = request.getRequestURI().substring("/auth/".length());
        model.addAttribute("kind", kind);
        return "identity/request";
    }

    @PostMapping({"/auth/register", "/auth/reset"})
    String request(@RequestParam(defaultValue="") String email, HttpServletRequest request, Model model) {
        String kind = request.getRequestURI().endsWith("register") ? "register" : "reset";
        model.addAttribute("kind", kind);
        try {
            if (kind.equals("register")) identity.requestRegistration(email, addresses.of(request), requestId(request));
            else identity.requestReset(email, addresses.of(request), requestId(request));
            model.addAttribute("notice", "auth.notice.sent");
        } catch (IllegalArgumentException ex) { model.addAttribute("error", "auth.error.email"); }
        return "identity/request";
    }

    @GetMapping({"/auth/register/complete", "/auth/reset/complete"})
    String completeForm(@RequestParam(defaultValue="") String token, HttpServletRequest request, Model model) {
        boolean registration = request.getRequestURI().contains("/register/");
        model.addAttribute("kind", registration ? "register" : "reset");
        boolean valid = identity.validToken(token, registration ? "REGISTRATION" : "PASSWORD_RESET", addresses.of(request));
        model.addAttribute("valid", valid);
        if (valid) model.addAttribute("token", token);
        return "identity/complete";
    }

    @PostMapping({"/auth/register/complete", "/auth/reset/complete"})
    String complete(@RequestParam(defaultValue="") String token, @RequestParam(defaultValue="") String name,
            @RequestParam(defaultValue="") String password, @RequestParam(defaultValue="") String passwordConfirmation,
            @RequestParam(defaultValue="false") boolean terms, HttpServletRequest request, Model model) {
        boolean registration = request.getRequestURI().contains("/register/");
        boolean done = false;
        if (password.equals(passwordConfirmation)) {
            try {
                if (registration) done = identity.completeRegistration(token, name, password, terms, addresses.of(request), requestId(request));
                else {
                    UUID user = identity.completeReset(token, password, addresses.of(request), requestId(request));
                    if (user != null) { sessions.revokeAll(user); sessions.signOut(request); done = true; }
                }
            } catch (IllegalArgumentException ex) { /* Generic failure without reflecting a password or token. */ }
        }
        if (done) return "redirect:/auth/login?completed";
        model.addAttribute("kind", registration ? "register" : "reset");
        boolean valid = identity.validToken(token, registration ? "REGISTRATION" : "PASSWORD_RESET", addresses.of(request));
        model.addAttribute("valid", valid);
        if (valid) model.addAttribute("token", token);
        model.addAttribute("error", "auth.error.complete");
        return "identity/complete";
    }

    @PostMapping("/auth/login")
    String login(@RequestParam(defaultValue="") String email, @RequestParam(defaultValue="") String password,
            HttpServletRequest request, Model model) {
        var user = identity.authenticatePassword(email, password, addresses.of(request), requestId(request));
        if (user != null) {
            if (user.mfa() || user.role().equals("ADMIN")) {
                sessions.signOut(request);
                var partial=request.getSession(true);
                request.changeSessionId();
                partial.setMaxInactiveInterval(300);
                partial.setAttribute("mfaChallengeId",mfa.challenge(user));
                return user.mfa() ? "redirect:/auth/mfa" : "redirect:/auth/mfa/setup";
            }
            sessions.signIn(request, user); return "redirect:/app";
        }
        model.addAttribute("kind", "login");
        model.addAttribute("error", "auth.error.login");
        return "identity/request";
    }

    @PostMapping("/auth/logout")
    String logout(HttpServletRequest request) { sessions.signOut(request); return "redirect:/auth/login"; }

    @GetMapping("/app")
    String dashboard(HttpServletRequest request, Model model) {
        var user = (IdentityService.User) request.getAttribute("currentUser");
        if (user.role().equals("ADMIN")) return "redirect:/admin";
        model.addAttribute("displayName", user.name());
        model.addAttribute("demoSummary",invoices.list(user.id(),null,"","","","","created-desc",0,5));
        return "identity/dashboard";
    }

    @GetMapping("/app/security/sessions")
    String activeSessions(HttpServletRequest request, Model model) {
        var user = (IdentityService.User) request.getAttribute("currentUser");
        model.addAttribute("sessions", sessions.list(user.id(), request.getSession(false).getId()));
        return "identity/sessions";
    }

    @PostMapping("/app/security/sessions/revoke")
    String revokeSession(@RequestParam(defaultValue="") String handle, HttpServletRequest request) {
        var user = (IdentityService.User) request.getAttribute("currentUser");
        if (!sessions.revoke(user.id(), handle, request)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        return request.getSession(false) == null ? "redirect:/auth/login" : "redirect:/app/security/sessions";
    }

    @PostMapping("/app/security/sessions/revoke-others")
    String revokeOthers(HttpServletRequest request) {
        var user = (IdentityService.User) request.getAttribute("currentUser");
        sessions.revokeOthers(user.id(), request);
        return "redirect:/app/security/sessions";
    }

    private static UUID requestId(HttpServletRequest request) {
        Object id = request.getAttribute("requestId");
        return id instanceof String value ? UUID.fromString(value) : UUID.randomUUID();
    }
}
