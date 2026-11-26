package com.keirogrid.platform.web;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@Controller
public class PublicPageController {
    private static final Map<String, List<String>> SECTIONS = Map.of(
            "features", List.of("features.public", "features.accounts", "features.stores", "features.invoices"),
            "security", List.of("security.browser", "security.data", "security.identity", "security.review"),
            "pricing", List.of("pricing.education", "pricing.future", "pricing.team"),
            "docs", List.of("docs.start", "docs.demo", "docs.states", "docs.integration"),
            "faq", List.of("faq.registration", "faq.demo", "faq.store", "faq.wallet", "faq.expiry", "faq.price", "faq.real", "faq.https"),
            "contacts", List.of("contacts.owner", "contacts.secrets", "contacts.security"),
            "privacy", List.of("privacy.current", "privacy.cookies", "privacy.future", "privacy.contact"),
            "terms", List.of("terms.education", "terms.funds", "terms.testing", "terms.future"));

    @GetMapping("/{page:features|security|pricing|docs|faq|contacts|privacy|terms}")
    String page(@PathVariable String page, Model model) {
        model.addAttribute("page", page);
        model.addAttribute("sections", SECTIONS.get(page));
        return "public/information";
    }
}
