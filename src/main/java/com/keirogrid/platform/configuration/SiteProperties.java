package com.keirogrid.platform.configuration;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("keirogrid")
public record SiteProperties(URI publicBaseUrl, String processingMode, String smtpFrom) {
    public SiteProperties {
        if (publicBaseUrl == null || !"https".equals(publicBaseUrl.getScheme())
                || publicBaseUrl.getHost() == null || publicBaseUrl.getRawUserInfo() != null
                || publicBaseUrl.getPort() == 0 || publicBaseUrl.getPort() > 65535
                || publicBaseUrl.getRawQuery() != null || publicBaseUrl.getRawFragment() != null
                || !(publicBaseUrl.getRawPath().isEmpty() || "/".equals(publicBaseUrl.getRawPath()))) {
            throw new IllegalArgumentException("PUBLIC_BASE_URL must be an HTTPS origin");
        }
        if (!"DEMO".equals(processingMode)) {
            throw new IllegalArgumentException("Only DEMO processing is supported");
        }
        if (smtpFrom == null || smtpFrom.isBlank() || smtpFrom.contains("\r") || smtpFrom.contains("\n")) {
            throw new IllegalArgumentException("SMTP_FROM must be configured");
        }
    }
}
