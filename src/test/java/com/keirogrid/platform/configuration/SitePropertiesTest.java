package com.keirogrid.platform.configuration;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

class SitePropertiesTest {
    @ParameterizedTest
    @ValueSource(strings = {"http://localhost", "https://user:pass@example.org", "https://example.org/path",
            "https://example.org?x=1", "https://example.org#fragment", "//example.org",
            "https://example.org:0", "https://example.org:99999", "https://example.org/%2F"})
    void rejectsUnsafePublicOrigins(String url) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SiteProperties(URI.create(url), "DEMO", "test@site.invalid"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"LIVE", "demo", "UNKNOWN", ""})
    void liveAndUnknownProcessingCannotStart(String mode) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SiteProperties(URI.create("https://localhost"), mode, "test@site.invalid"));
    }

    @Test
    void acceptsHttpsOrigin() {
        assertThat(new SiteProperties(URI.create("https://localhost"), "DEMO", "test@site.invalid").processingMode()).isEqualTo("DEMO");
    }

    @Test
    void productionFailsClosedOnMissingSecrets() {
        var site = new SiteProperties(URI.create("https://merchant.example.org"), "DEMO", "noreply@example.org");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(new MockEnvironment(), site).afterPropertiesSet());
    }

    @Test
    void productionRejectsLongPlaceholderSecrets() {
        var env = new MockEnvironment().withProperty("spring.datasource.password", "change-me-this-is-only-a-placeholder");
        var site = new SiteProperties(URI.create("https://merchant.example.org"), "DEMO", "noreply@example.org");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet());
    }

    @Test
    void productionRejectsMissingSmtpTlsAndLocalOrigin() {
        var env = new MockEnvironment().withProperty("spring.datasource.password", "a".repeat(64))
                .withProperty("spring.data.redis.password", "b".repeat(64));
        var site = new SiteProperties(URI.create("https://merchant.example.org"), "DEMO", "noreply@example.org");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet());
        env.withProperty("spring.mail.properties.mail.smtp.starttls.required", "true")
                .withProperty("spring.mail.properties.mail.smtp.starttls.enable", "true")
                .withProperty("spring.mail.properties.mail.smtp.auth", "true")
                .withProperty("spring.mail.properties.mail.smtp.ssl.checkserveridentity", "true")
                .withProperty("spring.mail.username", "sender@example.org")
                .withProperty("spring.mail.password", "test-only-not-a-production-credential");
        assertThatCode(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet()).doesNotThrowAnyException();
        env.withProperty("spring.mail.properties.mail.smtp.starttls.enable", "false");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet());
        env.withProperty("spring.mail.properties.mail.smtp.ssl.enable", "true");
        assertThatCode(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet()).doesNotThrowAnyException();
        env.withProperty("spring.mail.properties.mail.smtp.auth", "false");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet());
        env.withProperty("spring.mail.properties.mail.smtp.auth", "true")
                .withProperty("spring.mail.properties.mail.smtp.ssl.checkserveridentity", "false");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, site).afterPropertiesSet());
        env.withProperty("spring.mail.properties.mail.smtp.ssl.checkserveridentity", "true");
        var localSite = new SiteProperties(URI.create("https://localhost"), "DEMO", "noreply@example.org");
        assertThatIllegalStateException().isThrownBy(() -> new ProductionConfigurationGuard(env, localSite).afterPropertiesSet());
    }
}
