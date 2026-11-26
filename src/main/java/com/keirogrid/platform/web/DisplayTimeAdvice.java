package com.keirogrid.platform.web;

import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.merchant.MerchantService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

@ControllerAdvice(basePackages = {"com.keirogrid.identity.web", "com.keirogrid.merchant",
        "com.keirogrid.invoice", "com.keirogrid.admin", "com.keirogrid.support"})
public class DisplayTimeAdvice {
    private final ObjectProvider<MerchantService> merchants;

    public DisplayTimeAdvice(ObjectProvider<MerchantService> merchants) {
        this.merchants = merchants;
    }

    @ModelAttribute("displayTime")
    public DisplayTime displayTime(HttpServletRequest request) {
        ZoneId zone = ZoneOffset.UTC;
        if (request.getAttribute("currentUser") instanceof IdentityService.User user) {
            zone = ZoneId.of(merchants.getObject().profile(user.id()).timezone());
        }
        return new DisplayTime(zone);
    }

    public record DisplayTime(ZoneId zone) {
        private static final DateTimeFormatter FORMAT =
                DateTimeFormatter.ofPattern("dd.MM.uuuu HH:mm:ss XXX", Locale.forLanguageTag("ru"));

        public String format(TemporalAccessor value) {
            return value == null ? "—" : FORMAT.withZone(zone).format(Instant.from(value));
        }
    }
}
