package com.keirogrid.platform.configuration;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@Profile("prod")
public class ProductionConfigurationGuard implements InitializingBean {
    private final Environment environment;
    private final SiteProperties site;

    public ProductionConfigurationGuard(Environment environment, SiteProperties site) {
        this.environment = environment;
        this.site = site;
    }

    @Override
    public void afterPropertiesSet() {
        for (String key : new String[] {"spring.datasource.password", "spring.data.redis.password"}) {
            String value = environment.getProperty(key, "");
            if (value.length() < 24 || value.toLowerCase(java.util.Locale.ROOT)
                    .matches(".*(change.?me|example|placeholder|password|dev.secret).*")) {
                throw new IllegalStateException("Missing or placeholder production secret: " + key);
            }
        }
        String host = site.publicBaseUrl().getHost();
        if ("localhost".equals(host) || host.endsWith(".localhost") || host.endsWith(".example") || host.endsWith(".invalid")
                || host.equals("127.0.0.1") || host.equals("[::1]") || site.smtpFrom().endsWith(".invalid")) {
            throw new IllegalStateException("Production requires an actual public origin and SMTP sender");
        }
        boolean implicitTls = environment.getProperty("spring.mail.properties.mail.smtp.ssl.enable", Boolean.class, false);
        boolean requiredStartTls = environment.getProperty("spring.mail.properties.mail.smtp.starttls.enable", Boolean.class, false)
                && environment.getProperty("spring.mail.properties.mail.smtp.starttls.required", Boolean.class, false);
        if (!(implicitTls || requiredStartTls)
                || !environment.getProperty("spring.mail.properties.mail.smtp.ssl.checkserveridentity", Boolean.class, false)) {
            throw new IllegalStateException("Production SMTP requires TLS and hostname verification");
        }
        String smtpPassword = environment.getProperty("spring.mail.password", "");
        if (!environment.getProperty("spring.mail.properties.mail.smtp.auth", Boolean.class, false)
                || environment.getProperty("spring.mail.username", "").isBlank() || smtpPassword.isBlank()
                || smtpPassword.toLowerCase(java.util.Locale.ROOT).matches(".*(change.?me|placeholder|dev.secret).*")) {
            throw new IllegalStateException("Production SMTP credentials must be configured");
        }
    }
}
