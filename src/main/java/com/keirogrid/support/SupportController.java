package com.keirogrid.support;

import com.keirogrid.identity.service.IdentityService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class SupportController {
    private final SupportService support;
    public SupportController(SupportService support) { this.support = support; }

    @GetMapping({"/app/support", "/admin/support"})
    String list(@RequestParam(defaultValue="") String status, @RequestParam(defaultValue="0") int page,
            HttpServletRequest request, Model model) {
        attributes(request, model);
        try { model.addAttribute("tickets", support.list(user(request), admin(request), status, page)); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        model.addAttribute("filter", status);
        return "support/list";
    }

    @GetMapping("/app/support/new")
    String form(HttpServletRequest request, Model model) {
        attributes(request, model);
        if (!model.containsAttribute("subject")) model.addAttribute("subject", "");
        if (!model.containsAttribute("body")) model.addAttribute("body", "");
        if (!model.containsAttribute("category")) model.addAttribute("category", "QUESTION");
        return "support/form";
    }

    @PostMapping("/app/support")
    String create(@RequestParam(defaultValue="") String subject, @RequestParam(defaultValue="QUESTION") String category,
            @RequestParam(defaultValue="") String body, HttpServletRequest request, Model model) {
        try {
            UUID id = support.create(user(request), subject, category, body, requestId(request));
            return "redirect:/app/support/" + id;
        } catch (IllegalArgumentException ex) {
            model.addAttribute("error", "Проверьте тему (3–120 символов), категорию и описание (10–4000 символов).");
            model.addAttribute("subject", subject); model.addAttribute("body", body); model.addAttribute("category", category);
            return form(request, model);
        }
    }

    @GetMapping({"/app/support/{id}", "/admin/support/{id}"})
    String thread(@PathVariable UUID id, HttpServletRequest request, Model model) {
        attributes(request, model);
        model.addAttribute("thread", support.thread(user(request), admin(request), id, requestId(request)));
        return "support/thread";
    }

    @PostMapping({"/app/support/{id}/messages", "/admin/support/{id}/messages"})
    String reply(@PathVariable UUID id, @RequestParam(defaultValue="") String body,
            HttpServletRequest request, Model model) {
        try { support.reply(user(request), admin(request), id, body, requestId(request)); }
        catch (IllegalArgumentException ex) {
            model.addAttribute("error", "Введите сообщение длиной от 1 до 4000 символов.");
            model.addAttribute("body", body);
            return thread(id, request, model);
        }
        return "redirect:" + base(request) + "/" + id;
    }

    @PostMapping("/admin/support/{id}/status")
    String status(@PathVariable UUID id, @RequestParam String status, @RequestParam long version,
            HttpServletRequest request) {
        try { support.changeStatus(user(request), id, status, version, requestId(request)); }
        catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        return "redirect:/admin/support/" + id;
    }

    private static void attributes(HttpServletRequest request, Model model) {
        model.addAttribute("adminView", admin(request));
        model.addAttribute("basePath", base(request));
        model.addAttribute("statuses", SupportService.Status.values());
        model.addAttribute("categories", SupportService.Category.values());
    }
    private static boolean admin(HttpServletRequest request) { return request.getRequestURI().startsWith("/admin/"); }
    private static String base(HttpServletRequest request) { return admin(request) ? "/admin/support" : "/app/support"; }
    private static UUID user(HttpServletRequest request) { return ((IdentityService.User) request.getAttribute("currentUser")).id(); }
    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute("requestId");
        return value instanceof String id ? UUID.fromString(id) : UUID.randomUUID();
    }
}
