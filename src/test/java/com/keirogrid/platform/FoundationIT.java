package com.keirogrid.platform;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.images.builder.Transferable;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Explicit -Pintegration gate. Missing Docker is a failure, never a skipped test. */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "spring.profiles.active=local"})
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@org.junit.jupiter.api.Timeout(45)
class FoundationIT {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class InvoiceTime {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        MutableClock invoiceClock(){return new MutableClock();}
    }
    static class MutableClock extends java.time.Clock {
        private final java.util.concurrent.atomic.AtomicReference<java.time.Instant> instant=new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.now());
        void advance(long seconds){instant.updateAndGet(value->value.plusSeconds(seconds));}
        @Override public java.time.Instant instant(){return instant.get();}
        @Override public java.time.ZoneId getZone(){return java.time.ZoneOffset.UTC;}
        @Override public java.time.Clock withZone(java.time.ZoneId zone){return java.time.Clock.fixed(instant(),zone);}
    }
    // Ephemeral test-only values, never production credentials.
    private static final String MIGRATOR_PASSWORD = UUID.randomUUID().toString();
    private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();
    private static final String REDIS_PASSWORD = UUID.randomUUID().toString();
    private static final Path IDENTITY_KEYS = testKeys();

    private static Path testKeys() {
        try {
            var path = java.nio.file.Files.createTempFile(Path.of(".tools"), "identity-it-", ".keys");
            var random = new java.security.SecureRandom();
            byte[] encryption = new byte[32];
            byte[] rate = new byte[32];
            random.nextBytes(encryption);
            random.nextBytes(rate);
            java.nio.file.Files.writeString(path, "active=test\ntest=" + java.util.HexFormat.of().formatHex(encryption)
                    + "\nrate=" + java.util.HexFormat.of().formatHex(rate));
            path.toFile().deleteOnExit();
            return path;
        } catch (java.io.IOException ex) { throw new IllegalStateException("Test keys unavailable", ex); }
    }

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("postgres@sha256:77f585114c32fbca283dc835b0596f4e52b51b4c6662d7810b2f4084f60a1873"))
            .withDatabaseName("keirogrid")
            .withUsername("postgres")
            .withPassword(UUID.randomUUID().toString())
            .withCopyToContainer(Transferable.of(MIGRATOR_PASSWORD, 0444), "/run/secrets/migrator_password")
            .withCopyToContainer(Transferable.of(RUNTIME_PASSWORD, 0444), "/run/secrets/runtime_password")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("deploy/postgres/001-roles.sql")),
                    "/docker-entrypoint-initdb.d/001-roles.sql");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse(
            "redis@sha256:3811787313eba226a2ef38658c6ccb91cd5e110edc89c37767de373120a0e5a0"))
            .withEnv("SESSION_NAMESPACE", "kg:integration:session")
            .withExposedPorts(6379)
            .withCopyToContainer(Transferable.of(REDIS_PASSWORD, 0444), "/run/secrets/redis_password")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("deploy/redis/start.sh")), "/etc/redis/start.sh")
            .withCommand("/bin/sh", "/etc/redis/start.sh");

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>(DockerImageName.parse(
            "axllent/mailpit@sha256:23fe39e81bde596a918000b3135c0f85dc8bb4c9ea6be274b051143f3e300387"))
            .withEnv("MP_SMTP_DISABLE_RDNS", "true")
            .withExposedPorts(1025);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        migrator().migrate();
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl()
                + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=keirogrid&connectTimeout=2&socketTimeout=3");
        registry.add("spring.datasource.username", () -> "keirogrid_runtime");
        registry.add("spring.datasource.password", () -> RUNTIME_PASSWORD);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
        registry.add("spring.data.redis.username", () -> "keirogrid");
        registry.add("spring.session.data.redis.namespace", () -> "kg:integration:session");
        registry.add("keirogrid.identity.secrets-file", () -> IDENTITY_KEYS.toString());
        registry.add("keirogrid.mail.worker-enabled", () -> false);
        registry.add("keirogrid.demo.worker-enabled", () -> false);
        registry.add("spring.mail.host", () -> MAILPIT.getHost().equals("localhost") ? "127.0.0.1" : MAILPIT.getHost());
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
    }

    @Autowired RedisIndexedSessionRepository sessions;
    @Autowired MockMvc mvc;
    @Autowired org.springframework.core.env.Environment environment;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired com.keirogrid.identity.service.IdentityService identity;
    @Autowired com.keirogrid.identity.service.IdentitySecrets secrets;
    @Autowired com.keirogrid.notification.MailQueue mail;
    @Autowired org.springframework.mail.javamail.JavaMailSender sender;
    @Autowired com.keirogrid.identity.service.IdentitySessionService identitySessions;
    @Autowired com.keirogrid.identity.service.MfaService mfa;
    @Autowired com.keirogrid.identity.service.EmailChangeService emailChanges;
    @Autowired com.keirogrid.merchant.MerchantService merchants;
    @Autowired com.keirogrid.invoice.DemoProcessingAdapter demo;
    @Autowired com.keirogrid.invoice.InvoiceService invoices;
    @Autowired MutableClock invoiceClock;
    @Autowired com.keirogrid.admin.AdminService administration;
    @Autowired com.keirogrid.identity.service.AccountSecurityService accountSecurity;
    @Autowired com.keirogrid.support.SupportService support;


    private static Flyway migrator() {
        return Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "keirogrid_migrator", MIGRATOR_PASSWORD)
                .defaultSchema("keirogrid").schemas("keirogrid").createSchemas(false).cleanDisabled(true).load();
    }

    private Connection runtime() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "keirogrid_runtime", RUNTIME_PASSWORD);
    }

    @Test
    @Order(1)
    void realMigrationsAreValidAndRepeatable() {
        assertThat(migrator().validateWithResult().validationSuccessful).isTrue();
        assertThat(migrator().migrate().migrationsExecuted).isZero();
        assertThat(migrator().info().current()).isNotNull();
        assertThat(migrator().info().pending()).isEmpty();
    }

    @Test
    @Order(2)
    void runtimeCanAppendAuditButCannotChangeHistoryOrSchema() throws SQLException {
        try (var connection = runtime(); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("SELECT value FROM keirogrid.platform_metadata WHERE name='processing_mode'")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString(1)).isEqualTo("DEMO");
            }
            try (var insert = connection.prepareStatement("INSERT INTO keirogrid.audit_events (id, occurred_at, action, target_type, result, request_id) VALUES (?, now(), ?, ?, ?, ?)")) {
                insert.setObject(1, UUID.randomUUID());
                insert.setString(2, "FOUNDATION_TEST");
                insert.setString(3, "SYSTEM");
                insert.setString(4, "SUCCESS");
                insert.setObject(5, UUID.randomUUID());
                assertThat(insert.executeUpdate()).isEqualTo(1);
            }
            for (String sql : new String[] {
                    "UPDATE keirogrid.audit_events SET action='tampered'", "DELETE FROM keirogrid.audit_events",
                    "TRUNCATE keirogrid.audit_events", "CREATE TABLE keirogrid.forbidden (id integer)",
                    "CREATE TABLE public.forbidden (id integer)", "DROP TABLE keirogrid.audit_events",
                    "UPDATE keirogrid.platform_metadata SET value='LIVE'"}) {
                assertThatExceptionOfType(SQLException.class).isThrownBy(() -> statement.execute(sql))
                        .satisfies(ex -> assertThat(ex.getSQLState()).isEqualTo("42501"));
            }
        }
    }

    @Test
    @Order(3)
    void sessionsPersistInRedisHaveAnIndexAndCanBeRevoked() {
        var session = sessions.createSession();
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "test-principal");
        session.setAttribute("securityVersion", 7L);
        session.setAttribute("mfaComplete", false);
        sessions.save(session);
        var restored = sessions.findById(session.getId());
        assertThat(restored).isNotNull();
        assertThat((Long) restored.getAttribute("securityVersion")).isEqualTo(7L);
        assertThat((Boolean) restored.getAttribute("mfaComplete")).isFalse();
        assertThat(sessions.findByPrincipalName("test-principal")).containsKey(session.getId());
        assertThat(restored.getMaxInactiveInterval()).isEqualTo(java.time.Duration.ofMinutes(30));
        sessions.deleteById(session.getId());
        assertThat(sessions.findById(session.getId())).isNull();
    }

    @Test
    @Order(4)
    void realInfrastructureDoesNotOpenPrivateRoutesOrManagementOnWebPort() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
        mvc.perform(get("/app")).andExpect(status().isForbidden());
        mvc.perform(get("/admin")).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/env")).andExpect(status().isForbidden());
    }

    @Test
    @Order(5)
    void managementHealthIsMinimalAndSeparateFromWebListener() throws Exception {
        int webPort = environment.getRequiredProperty("local.server.port", Integer.class);
        int managementPort = environment.getRequiredProperty("local.management.port", Integer.class);
        assertThat(webPort).isNotEqualTo(managementPort);
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var readiness = request(client, managementPort, "/actuator/health/readiness");
            assertThat(readiness.statusCode()).isEqualTo(200);
            assertThat(readiness.body()).isEqualTo("{\"status\":\"UP\"}");
            assertThat(request(client, webPort, "/actuator/health").statusCode()).isEqualTo(403);
            assertThat(request(client, managementPort, "/actuator/env").statusCode()).isEqualTo(403);
            assertThat(request(client, managementPort, "/actuator/metrics/keirogrid.mail.backlog").statusCode()).isEqualTo(200);
            assertThat(request(client, managementPort, "/actuator/metrics/keirogrid.demo.backlog").body()).contains("keirogrid.demo.backlog").doesNotContain("password","public_token","merchantId");
            assertThat(request(client, webPort, "/actuator/metrics").statusCode()).isEqualTo(403);
        }
    }

    @Test
    @Order(6)
    void redisRuntimeCannotChangeServerConfigurationOrAccessOtherNamespaces() {
        assertThatThrownBy(() -> redis.opsForValue().set("outside-keirogrid", "forbidden"))
                .hasStackTraceContaining("NOPERM");
        assertThatThrownBy(() -> redis.execute((org.springframework.data.redis.core.RedisCallback<Object>)
                connection -> connection.execute("CONFIG", "GET".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        "maxmemory".getBytes(java.nio.charset.StandardCharsets.US_ASCII))))
                .hasStackTraceContaining("NOPERM");
    }

    @Test
    @Order(8)
    void bootstrapIsExplicitIdempotentAndDoesNotEnableAdminWithoutMfa() throws Exception {
        String email="operator-"+UUID.randomUUID()+"@example.com";
        try(var connection=runtime()) {
            assertThat(com.keirogrid.identity.service.AdminBootstrap.bootstrap(connection,email,"A bootstrap secret phrase 725!","Оператор")).isTrue();
            assertThat(com.keirogrid.identity.service.AdminBootstrap.bootstrap(connection,"second-"+email,"A bootstrap secret phrase 725!","Другой оператор")).isFalse();
        }
        var row=db.queryForMap("SELECT global_role,mfa_enabled FROM users WHERE email_normalized=?",email);
        assertThat(row.get("global_role")).isEqualTo("ADMIN");
        assertThat(row.get("mfa_enabled")).isEqualTo(false);
        assertThat(db.queryForObject("SELECT count(*) FROM users WHERE email_normalized=?",Long.class,"second-"+email)).isZero();
    }

    @Test
    @Order(10)
    void registrationSendsRealSmtpAndCreatesExactlyOneAccountAndMerchant() throws Exception {
        String email = "owner-" + UUID.randomUUID() + "@example.com";
        identity.requestRegistration(email, "registration-test", UUID.randomUUID());
        var job = db.queryForMap("SELECT * FROM mail_jobs WHERE token_id IN (SELECT id FROM auth_tokens WHERE registration_id IN (SELECT id FROM registration_requests WHERE email_normalized=?))", email);
        assertThat(new String((byte[]) job.get("encrypted_payload"), java.nio.charset.StandardCharsets.UTF_8)).doesNotContain(email);
        String token = tokenFrom(job);
        mvc.perform(get("/auth/register/complete").param("token", token)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"password\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("??"))));
        assertThat(identity.validToken(token, "REGISTRATION", "read-only-test")).isTrue();
        assertThat(identity.validToken(token, "PASSWORD_RESET", "read-only-test")).isFalse();
        assertThat(mail.deliverOne()).isTrue();
        // A cold Docker Desktop port mapping can time out on the first SMTP connection.
        // Exercise the durable retry without sleeping through the production backoff.
        for (int retry=0; retry<2 && !"SENT".equals(db.queryForObject("SELECT status FROM mail_jobs WHERE id=?", String.class, job.get("id"))); retry++) {
            db.update("UPDATE mail_jobs SET due_at=now() WHERE id=? AND status='READY'", job.get("id"));
            mail.deliverOne();
        }
        assertThat(db.queryForObject("SELECT status FROM mail_jobs WHERE id=?", String.class, job.get("id"))).isEqualTo("SENT");
        assertThat(db.queryForObject("SELECT encrypted_payload IS NULL FROM mail_jobs WHERE id=?", Boolean.class, job.get("id"))).isTrue();

        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> identity.completeRegistration(token, "Владелец", "A long unique test phrase 428!", true, "complete-test", UUID.randomUUID()));
            var second = pool.submit(() -> identity.completeRegistration(token, "Владелец", "A long unique test phrase 428!", true, "complete-test", UUID.randomUUID()));
            assertThat(java.util.List.of(first.get(), second.get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM users WHERE email_normalized=?", Long.class, email)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM merchants m JOIN users u ON m.owner_user_id=u.id WHERE u.email_normalized=?", Long.class, email)).isEqualTo(1);
        assertThat(identity.validToken(token, "REGISTRATION", "read-only-test")).isFalse();
        String hash = db.queryForObject("SELECT password_hash FROM users WHERE email_normalized=?", String.class, email);
        assertThat(hash).startsWith("$argon2id$").doesNotContain("A long unique test phrase");
        long jobs = db.queryForObject("SELECT count(*) FROM mail_jobs", Long.class);
        identity.requestRegistration(email, "existing-account-test", UUID.randomUUID());
        assertThat(db.queryForObject("SELECT count(*) FROM mail_jobs", Long.class)).isEqualTo(jobs);
    }

    @Test
    @Order(11)
    void formsRequireCsrfAndNeverEchoPassword() throws Exception {
        for (String path : new String[] {"/auth/login", "/auth/register", "/auth/reset"}) {
            mvc.perform(get(path)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")));
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(formPost("/auth/login")
                .param("email", "missing@example.com").param("password", "Never echo this test password 731"))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("Never echo this test password"))));
        mvc.perform(get("/auth/logout")).andExpect(status().isForbidden());
    }

    @Test
    @Order(12)
    void loginRotatesSessionAndResetRevokesItWithoutDisablingMfa() throws Exception {
        var account = createAccount("session-test");
        String email = account[0];
        var anonymous = sessions.createSession();
        anonymous.setAttribute("preLogin", true);
        sessions.save(anonymous);
        var login = mvc.perform(formPost("/auth/login").cookie(sessionCookie(anonymous.getId()))
                .param("email", email).param("password", account[1]).secure(true))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app")).andReturn().getResponse();
        var cookie = login.getCookie("__Host-keirogrid-session");
        assertThat(cookie).isNotNull();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getDomain()).isNull();
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(sessions.findById(anonymous.getId())).isNull();
        String newId = new String(java.util.Base64.getDecoder().decode(cookie.getValue()), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(newId).isNotEqualTo(anonymous.getId());
        var principal = identity.authenticatePassword(email, account[1], "session-direct", UUID.randomUUID());
        mvc.perform(get("/app").cookie(cookie)).andExpect(status().isOk());
        db.update("UPDATE users SET mfa_enabled=true WHERE id=?", principal.id());
        identity.requestReset(email, "reset-test", UUID.randomUUID());
        var job = db.queryForMap("SELECT * FROM mail_jobs WHERE user_id=? AND template_code='PASSWORD_RESET'", principal.id());
        String reset = tokenFrom(job);
        assertThat(identity.completeReset(reset, "A changed unique test phrase 639!", "reset-complete", UUID.randomUUID())).isEqualTo(principal.id());
        mvc.perform(get("/app").cookie(cookie)).andExpect(status().isForbidden());
        assertThat(identity.completeReset(reset, "A changed unique test phrase 639!", "reset-complete", UUID.randomUUID())).isNull();
        assertThat(db.queryForObject("SELECT mfa_enabled FROM users WHERE id=?", Boolean.class, principal.id())).isTrue();
        var partial=mvc.perform(formPost("/auth/login").param("email",email).param("password","A changed unique test phrase 639!"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/mfa")).andReturn().getResponse();
        mvc.perform(get("/app").cookie(partial.getCookie("__Host-keirogrid-session"))).andExpect(status().isForbidden());
        db.update("UPDATE users SET mfa_enabled=false WHERE id=?", principal.id());
        assertThat(identity.authenticatePassword(email, account[1], "old-password", UUID.randomUUID())).isNull();
        assertThat(identity.authenticatePassword(email, "A changed unique test phrase 639!", "new-password", UUID.randomUUID())).isNotNull();
    }

    @Test
    @Order(12)
    void publicNavigationPreservesRealLoginAndLogoutStillRevokesSession() throws Exception {
        var account = createAccount("public-navigation");
        var login = mvc.perform(formPost("/auth/login")
                        .param("email", account[0]).param("password", account[1]))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app"))
                .andReturn().getResponse();
        var cookie = login.getCookie("__Host-keirogrid-session");
        assertThat(cookie).isNotNull();
        String sessionId = new String(java.util.Base64.getDecoder().decode(cookie.getValue()),
                java.nio.charset.StandardCharsets.UTF_8);
        for (String path : new String[] {"/", "/features", "/security", "/docs", "/faq", "/status", "/pricing",
                "/contacts", "/privacy", "/terms", "/auth/login", "/auth/register", "/auth/reset"}) {
            String html = mvc.perform(get(path).secure(true).cookie(cookie)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(html.substring(html.indexOf("<header"), html.indexOf("</header>")))
                    .as("Authenticated header at %s", path).contains("href=\"/app\"")
                    .doesNotContain("href=\"/auth/login\"", "href=\"/auth/register\"");
            mvc.perform(get("/app").secure(true).cookie(cookie)).andExpect(status().isOk());
            assertThat(sessions.findById(sessionId)).isNotNull();
        }
        mvc.perform(formPost("/app", cookie).with(request -> {
                    request.setRequestURI("/auth/logout"); return request;
                }))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/login"));
        assertThat(sessions.findById(sessionId)).isNull();
        mvc.perform(get("/faq").secure(true).cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("href=\"/auth/login\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("href=\"/app\""))));
        mvc.perform(get("/app").secure(true).cookie(cookie)).andExpect(status().isForbidden());
    }

    @Test
    @Order(13)
    void newerRegistrationInvalidatesOldLinkAndExpiredLinksCannotCreateUsers() throws Exception {
        String email = "replace-" + UUID.randomUUID() + "@example.com";
        identity.requestRegistration(email, "replace-ip", UUID.randomUUID());
        var oldJob = registrationJob(email);
        String oldToken = tokenFrom(oldJob);
        db.update("UPDATE registration_requests SET last_sent_at=now()-interval '61 seconds' WHERE email_normalized=?", email);
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secrets.rateKey(), "HmacSHA256"));
        redis.delete("kg:local:rate:registration:" + java.util.HexFormat.of().formatHex(mac.doFinal(
                ("cooldown:" + email).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        identity.requestRegistration(email, "replace-ip", UUID.randomUUID());
        assertThat(identity.validToken(oldToken, "REGISTRATION", "replace-token-ip")).isFalse();
        var newJob = registrationJob(email);
        String newToken = tokenFrom(newJob);
        assertThat(newToken).isNotEqualTo(oldToken);
        db.update("UPDATE auth_tokens SET expires_at=now()-interval '1 second' WHERE id=?", newJob.get("token_id"));
        assertThat(identity.completeRegistration(newToken, "Expired User", "A long unique test phrase 428!", true,
                "expired-ip", UUID.randomUUID())).isFalse();
        assertThat(db.queryForObject("SELECT count(*) FROM users WHERE email_normalized=?", Long.class, email)).isZero();
    }

    @Test
    @Order(14)
    void failedSmtpKeepsEncryptedJobAndRetryClearsItAfterDelivery() throws Exception {
        for (int index=0; index<30 && mail.deliverOne(); index++) { /* Drain previous test jobs. */ }
        String email = "retry-" + UUID.randomUUID() + "@example.com";
        identity.requestRegistration(email, "smtp-retry", UUID.randomUUID());
        var job = registrationJob(email);
        var smtp = (org.springframework.mail.javamail.JavaMailSenderImpl) sender;
        int port = smtp.getPort();
        try (var unavailable = new java.net.ServerSocket(0)) {
            int unused = unavailable.getLocalPort();
            unavailable.close();
            smtp.setPort(unused);
            assertThat(mail.deliverOne()).isTrue();
        } finally { smtp.setPort(port); }
        var failed = db.queryForMap("SELECT * FROM mail_jobs WHERE id=?", job.get("id"));
        assertThat(failed.get("status")).isEqualTo("READY");
        assertThat(failed.get("attempts")).isEqualTo(1);
        assertThat(failed.get("encrypted_payload")).isNotNull();
        assertThat(failed.get("last_error_code")).isEqualTo("SMTP_UNAVAILABLE");
        db.update("UPDATE mail_jobs SET due_at=now() WHERE id=?", job.get("id"));
        assertThat(mail.deliverOne()).isTrue();
        assertThat(db.queryForObject("SELECT status FROM mail_jobs WHERE id=?", String.class, job.get("id"))).isEqualTo("SENT");
        assertThat(db.queryForObject("SELECT encrypted_payload IS NULL FROM mail_jobs WHERE id=?", Boolean.class, job.get("id"))).isTrue();
    }

    @Test
    @Order(15)
    void sessionControlsAreOwnerScopedAndAbsoluteLifetimeIsEnforced() throws Exception {
        String[] owner = createAccount("sessions-owner");
        String[] other = createAccount("sessions-other");
        UUID ownerId = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, owner[0]);
        UUID otherId = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, other[0]);
        var current = authenticatedSession(ownerId);
        var another = authenticatedSession(ownerId);
        var foreign = authenticatedSession(otherId);
        var cookie = sessionCookie(current.getId());
        var foreignHandle = identitySessions.list(otherId, foreign.getId()).getFirst().handle();
        mvc.perform(get("/app/security/sessions").cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(current.getId()))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(foreignHandle))));
        var csrf = formPost("/auth/login");
        mvc.perform(csrf.with(request -> { request.setRequestURI("/app/security/sessions/revoke"); return request; })
                .cookie(cookie).param("handle", foreignHandle)).andExpect(status().isNotFound());
        assertThat(sessions.findById(foreign.getId())).isNotNull();
        mvc.perform(formPost("/auth/login").with(request -> {
            request.setRequestURI("/app/security/sessions/revoke-others"); return request;
        }).cookie(cookie)).andExpect(status().is3xxRedirection());
        assertThat(sessions.findById(another.getId())).isNull();
        assertThat(sessions.findById(current.getId())).isNotNull();
        assertThat(sessions.findById(foreign.getId())).isNotNull();
        current = sessions.findById(current.getId());
        current.setAttribute("createdAt", java.time.Instant.now().minusSeconds(43201).getEpochSecond());
        sessions.save(current);
        mvc.perform(get("/app").cookie(cookie)).andExpect(status().isForbidden());
    }

    @Test
    @Order(16)
    void mfaSetupLoginRecoveryAndRotationNeverBypassSecondFactor() throws Exception {
        String[] account=createAccount("mfa-owner");
        UUID id=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        var user=identity.byId(id);
        assertThat(mfa.beginSetup(user,"wrong-password","mfa-owner-ip",UUID.randomUUID())).isNull();
        var session=authenticatedSession(id);
        var cookie=sessionCookie(session.getId());
        var started=mvc.perform(formPost("/app/security/mfa",cookie).with(request -> {
            request.setRequestURI("/app/security/mfa/setup"); return request;
        }).param("password",account[1])).andExpect(status().isOk()).andReturn();
        String secret=(String)started.getModelAndView().getModel().get("secret");
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(db.queryForObject("SELECT mfa_enabled FROM users WHERE id=?",Boolean.class,id)).isFalse();
        var confirm=mvc.perform(formPost("/app/security/mfa",cookie).with(request -> {
            request.setRequestURI("/app/security/mfa/confirm"); return request;
        }).param("code",totp(secret,java.time.Instant.now().minusSeconds(30))))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn();
        @SuppressWarnings("unchecked") var codes=(java.util.List<String>)confirm.getModelAndView().getModel().get("codes");
        assertThat(codes).hasSize(10).doesNotHaveDuplicates();
        assertThat(sessions.findById(session.getId())).isNull();
        user=identity.byId(id);
        assertThat(user.mfa()).isTrue();
        assertThat(user.version()).isEqualTo(2);
        var stored=db.queryForMap("SELECT * FROM mfa_credentials WHERE user_id=?",id);
        assertThat(stored.get("setup_token_hash")).isNull();
        assertThat(new String((byte[])stored.get("encrypted_secret"),java.nio.charset.StandardCharsets.UTF_8)).doesNotContain(secret);
        var hashes=db.queryForList("SELECT code_digest FROM mfa_recovery_codes WHERE user_id=?",String.class,id);
        assertThat(hashes).hasSize(10).allMatch(value -> value.matches("[a-f0-9]{64}"));
        assertThat(mfa.setupView(user,"invalid-setup-token")).isNull();

        final var enabled=user;
        String first=mfa.challenge(user),second=mfa.challenge(user);
        String code=totp(secret,java.time.Instant.now());
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->mfa.completeLogin(first,code,"mfa-owner-ip",UUID.randomUUID()));
            var b=pool.submit(()->mfa.completeLogin(second,code,"mfa-owner-ip",UUID.randomUUID()));
            int accepted=(a.get()!=null?1:0)+(b.get()!=null?1:0);
            assertThat(accepted).isEqualTo(1);
        }
        var passwordStage=mvc.perform(formPost("/auth/login").param("email",account[0]).param("password",account[1]))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/mfa")).andReturn().getResponse();
        var partialCookie=passwordStage.getCookie("__Host-keirogrid-session");
        mvc.perform(get("/app").cookie(partialCookie)).andExpect(status().isForbidden());
        var completed=mvc.perform(formPost("/auth/mfa",partialCookie).param("code",codes.getFirst()))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app")).andReturn().getResponse();
        var fullCookie=completed.getCookie("__Host-keirogrid-session");
        assertThat(fullCookie.getValue()).isNotEqualTo(partialCookie.getValue());
        mvc.perform(get("/app").cookie(fullCookie)).andExpect(status().isOk());
        assertThat(mfa.completeLogin(mfa.challenge(enabled),codes.getFirst(),"mfa-owner-ip",UUID.randomUUID())).isNull();
        var replacement=mfa.regenerate(enabled,account[1],codes.get(1),"mfa-owner-ip",UUID.randomUUID());
        assertThat(replacement).hasSize(10).doesNotContainAnyElementsOf(codes);
        mvc.perform(get("/app").cookie(fullCookie)).andExpect(status().isForbidden());
        user=identity.byId(id);
        assertThat(mfa.disable(user,account[1],codes.get(2),"mfa-owner-ip",UUID.randomUUID())).isFalse();
        assertThat(mfa.disable(user,account[1],replacement.getFirst(),"mfa-owner-ip",UUID.randomUUID())).isTrue();
        assertThat(identity.byId(id).mfa()).isFalse();
        assertThat(db.queryForObject("SELECT count(*) FROM mfa_recovery_codes WHERE user_id=?",Long.class,id)).isZero();
    }

    @Test
    @Order(17)
    void adminCannotEnterBeforeEnrollmentAndChallengesStopAfterFiveFailures() throws Exception {
        String[] account=createAccount("mfa-admin");
        UUID id=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        db.update("UPDATE users SET global_role='ADMIN' WHERE id=?",id);
        var passwordStage=mvc.perform(formPost("/auth/login").param("email",account[0]).param("password",account[1]))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/mfa/setup")).andReturn().getResponse();
        var partial=passwordStage.getCookie("__Host-keirogrid-session");
        mvc.perform(get("/app").cookie(partial)).andExpect(status().isForbidden());
        mvc.perform(get("/admin").cookie(partial)).andExpect(status().isForbidden());
        var started=mvc.perform(formPost("/auth/mfa/setup",partial)).andExpect(status().isOk()).andReturn();
        String secret=(String)started.getModelAndView().getModel().get("secret");
        var confirmed=mvc.perform(formPost("/auth/mfa/setup",partial).with(request -> {
            request.setRequestURI("/auth/mfa/setup/confirm");return request;
        }).param("code",totp(secret,java.time.Instant.now().minusSeconds(30))))
                .andExpect(status().isOk()).andReturn();
        @SuppressWarnings("unchecked") var codes=(java.util.List<String>)confirmed.getModelAndView().getModel().get("codes");
        assertThat(codes).hasSize(10);
        var admin=identity.byId(id);
        assertThat(admin.mfa()).isTrue();
        assertThat(mfa.disable(admin,account[1],codes.getFirst(),"admin-disable",UUID.randomUUID())).isFalse();
        String challenge=mfa.challenge(admin);
        for(int attempt=0;attempt<5;attempt++) assertThat(mfa.completeLogin(challenge,"invalid-code","admin-bad-code",UUID.randomUUID())).isNull();
        assertThat(mfa.pending(challenge)).isNull();
        assertThat(mfa.completeLogin(challenge,codes.getFirst(),"admin-bad-code",UUID.randomUUID())).isNull();
        String newChallenge=mfa.challenge(admin);
        db.update("UPDATE users SET security_version=security_version+1 WHERE id=?",id);
        assertThat(mfa.pending(newChallenge)).isNull();
    }

    @Test
    @Order(18)
    void emailChangeNeedsBothSidesAndRevokesSessionsAndRecoveryTokens() throws Exception {
        String[] account=createAccount("email-owner");
        UUID id=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        var user=identity.byId(id);
        var session=authenticatedSession(id);
        identity.requestReset(account[0],"email-old-reset",UUID.randomUUID());
        String reset=tokenFrom(db.queryForMap("SELECT * FROM mail_jobs WHERE user_id=? AND template_code='PASSWORD_RESET'",id));
        String target="new-owner-"+UUID.randomUUID()+"@example.com";
        assertThat(emailChanges.request(user,target,account[1],"","email-request",UUID.randomUUID())).isTrue();
        String oldToken=tokenFrom(emailJob(id,target,"EMAIL_OLD"));
        String newToken=tokenFrom(emailJob(id,target,"EMAIL_NEW"));
        assertThat(emailChanges.target(oldToken,"EMAIL_NEW","email-target")).isNull();
        mvc.perform(get("/auth/email/confirm-old").param("token",oldToken)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(target)));
        assertThat(identity.byId(id).email()).isEqualTo(account[0]);
        var first=mvc.perform(formPost("/auth/login").with(request->{request.setRequestURI("/auth/email/confirm-old");return request;}).param("token",oldToken))
                .andExpect(status().isOk()).andReturn();
        assertThat(first.getModelAndView().getModel().get("completed")).isEqualTo(false);
        assertThat(identity.byId(id).email()).isEqualTo(account[0]);
        assertThat(emailChanges.confirm(oldToken,"EMAIL_OLD","email-repeat",UUID.randomUUID())).isNull();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->emailChanges.confirm(newToken,"EMAIL_NEW","email-new-confirm",UUID.randomUUID()));
            var b=pool.submit(()->emailChanges.confirm(newToken,"EMAIL_NEW","email-new-confirm",UUID.randomUUID()));
            var results=java.util.Arrays.asList(a.get(),b.get());
            assertThat(results.stream().filter(java.util.Objects::nonNull).count()).isEqualTo(1);
            assertThat(results.stream().filter(java.util.Objects::nonNull).findFirst().orElseThrow().completed()).isTrue();
        }
        assertThat(identity.byId(id).email()).isEqualTo(target);
        assertThat(identity.byId(id).version()).isEqualTo(2);
        mvc.perform(get("/app").cookie(sessionCookie(session.getId()))).andExpect(status().isForbidden());
        assertThat(identity.completeReset(reset,"A stale reset password phrase 822!","email-old-reset-confirm",UUID.randomUUID())).isNull();
        assertThat(identity.authenticatePassword(account[0],account[1],"email-old-login",UUID.randomUUID())).isNull();
        assertThat(identity.authenticatePassword(target,account[1],"email-new-login",UUID.randomUUID())).isNotNull();
        assertThat(db.queryForObject("SELECT count(*) FROM mail_jobs WHERE user_id=? AND template_code='EMAIL_CHANGED'",Long.class,id)).isEqualTo(2);
    }

    @Test
    @Order(19)
    void emailRequestsCannotTakeAnotherAccountAndNewGenerationInvalidatesOldLinks() throws Exception {
        String[] account=createAccount("email-replace");
        String[] other=createAccount("email-taken");
        UUID id=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        var user=identity.byId(id);
        assertThat(emailChanges.request(user,other[0],account[1],"","email-taken-request",UUID.randomUUID())).isTrue();
        assertThat(db.queryForObject("SELECT count(*) FROM email_change_requests WHERE user_id=?",Long.class,id)).isZero();
        String first="first-"+UUID.randomUUID()+"@example.com";
        String second="second-"+UUID.randomUUID()+"@example.com";
        assertThat(emailChanges.request(user,first,account[1],"","email-replace-ip",UUID.randomUUID())).isTrue();
        String oldToken=tokenFrom(emailJob(id,first,"EMAIL_OLD"));
        assertThat(emailChanges.request(user,second,account[1],"","email-replace-ip",UUID.randomUUID())).isTrue();
        assertThat(emailChanges.target(oldToken,"EMAIL_OLD","email-replaced-token")).isNull();
        String newest=tokenFrom(emailJob(id,second,"EMAIL_NEW"));
        db.update("UPDATE users SET security_version=security_version+1 WHERE id=?",id);
        assertThat(emailChanges.target(newest,"EMAIL_NEW","email-stale-generation")).isNull();
        assertThat(identity.byId(id).email()).isEqualTo(account[0]);
    }

    @Test
    @Order(20)
    void storesAreOwnerScopedEscapeTextAndRejectStaleUpdates() throws Exception {
        String[] owner=createAccount("store-owner");
        String[] other=createAccount("store-other");
        UUID ownerId=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,owner[0]);
        UUID otherId=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,other[0]);
        var profile=merchants.profile(ownerId);
        merchants.updateProfile(ownerId,"Мой мерчант","Описание","contact@example.com","ru","UTC",profile.version(),UUID.randomUUID());
        assertThat(merchants.profile(ownerId).timezone()).isEqualTo("UTC");
        assertThat(identity.byId(ownerId).email()).isEqualTo(owner[0]);
        UUID store=merchants.createStore(ownerId,"<script>alert(1)</script>","<img src=x onerror=alert(1)>","https://example.com/shop","support@example.com",UUID.randomUUID());
        var ownerCookie=sessionCookie(authenticatedSession(ownerId).getId());
        var otherCookie=sessionCookie(authenticatedSession(otherId).getId());
        mvc.perform(get("/app/stores/"+store).cookie(ownerCookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script>"))));
        mvc.perform(get("/app/stores/"+store).cookie(otherCookie)).andExpect(status().isNotFound());
        mvc.perform(get("/app/stores").cookie(otherCookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("alert(1)"))));
        mvc.perform(get("/app/stores/new").cookie(ownerCookie)).andExpect(status().isOk());
        mvc.perform(get("/app/stores/"+store+"/edit").cookie(ownerCookie)).andExpect(status().isOk());
        mvc.perform(get("/app/profile").cookie(ownerCookie)).andExpect(status().isOk());
        assertThatThrownBy(()->merchants.updateStore(otherId,store,"Stolen store","","","support@example.com",0,UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex->assertThat(((org.springframework.web.server.ResponseStatusException)ex).getStatusCode().value()).isEqualTo(404));
        merchants.updateStore(ownerId,store,"Updated store","Safe description","https://example.com","support@example.com",0,UUID.randomUUID());
        assertThatThrownBy(()->merchants.updateStore(ownerId,store,"Stale overwrite","","","support@example.com",0,UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex->assertThat(((org.springframework.web.server.ResponseStatusException)ex).getStatusCode().value()).isEqualTo(409));
        assertThat(merchants.store(ownerId,store).name()).isEqualTo("Updated store");
        merchants.changeStoreStatus(ownerId,store,"ARCHIVED",1,UUID.randomUUID());
        assertThat(merchants.store(ownerId,store).status()).isEqualTo("ARCHIVED");
        assertThatThrownBy(()->merchants.changeStoreStatus(ownerId,store,"SUSPENDED",2,UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
        for(String bad:new String[]{"http://example.com","javascript:alert(1)","https://user:password@example.com"}) {
            assertThatIllegalArgumentException().isThrownBy(()->merchants.createStore(ownerId,"Bad website","",bad,"support@example.com",UUID.randomUUID()));
        }
    }

    @Test
    @Order(21)
    void storeLimitSurvivesConcurrentCreationAndSuspensionPreventsChanges() throws Exception {
        String[] owner=createAccount("store-cap");
        UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,owner[0]);
        for(int index=0;index<4;index++) merchants.createStore(user,"Store "+index,"","","support@example.com",UUID.randomUUID());
        java.util.concurrent.Callable<Boolean> create=()->{
            try {merchants.createStore(user,"Concurrent store","","","support@example.com",UUID.randomUUID());return true;}
            catch(org.springframework.web.server.ResponseStatusException ex) {
                if(ex.getStatusCode().value()==409)return false;throw ex;
            }
        };
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(create);var b=pool.submit(create);
            assertThat(java.util.List.of(a.get(),b.get())).containsExactlyInAnyOrder(true,false);
        }
        assertThat(merchants.stores(user)).hasSize(5);
        db.update("UPDATE merchants SET status='SUSPENDED' WHERE owner_user_id=?",user);
        assertThatThrownBy(()->merchants.createStore(user,"Suspended merchant","","","support@example.com",UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .satisfies(ex->assertThat(((org.springframework.web.server.ResponseStatusException)ex).getStatusCode().value()).isEqualTo(403));
        var suspended=merchants.profile(user);
        assertThatThrownBy(()->merchants.updateProfile(user,"Blocked edit","","support@example.com","ru","UTC",suspended.version(),UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        try(var connection=runtime();var statement=connection.createStatement()) {
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->statement.execute("DELETE FROM stores"))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test @Order(22)
    void invoicesAreIdempotentTenantScopedAndCheckoutDisclosesOnlyPublicFields() throws Exception {
        String[] account=createAccount("invoice-owner");
        UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        UUID merchant=merchants.profile(user).id();
        UUID store=merchants.createStore(user,"Public demo store","","","support@example.com",UUID.randomUUID());
        UUID other=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,createAccount("invoice-other")[0]);
        UUID otherStore=merchants.createStore(other,"Other store","","","support@example.com",UUID.randomUUID());
        String key=com.keirogrid.identity.domain.ActionToken.generate().value();
        java.util.concurrent.Callable<com.keirogrid.invoice.ProcessingGateway.Invoice> create=()->invoices.create(user,store,"ORDER-1","<script>demo</script>","<b>plain text</b>","25.5",30,key,UUID.randomUUID());
        com.keirogrid.invoice.ProcessingGateway.Invoice invoice;
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(create);var b=pool.submit(create);invoice=a.get();
            assertThat(b.get().id()).isEqualTo(invoice.id());assertThat(b.get().checkoutUrl()).isEqualTo(invoice.checkoutUrl());
        }
        assertThat(invoice.status()).isEqualTo("OPEN");assertThat(invoice.amount()).isEqualByComparingTo("25.500000");
        assertThat(invoice.events()).hasSize(1);
        assertThat(db.queryForObject("SELECT count(*) FROM invoices WHERE merchant_id=?",Long.class,merchant)).isEqualTo(1);
        assertThatThrownBy(()->invoices.create(user,store,"ORDER-1","Changed","","25.5",30,key,UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).satisfies(ex->assertThat(((org.springframework.web.server.ResponseStatusException)ex).getStatusCode().value()).isEqualTo(409));
        assertThatThrownBy(()->invoices.create(user,store,"ORDER-1","Title","","25.5",30,UUID.randomUUID().toString(),UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThatThrownBy(()->invoices.create(user,otherStore,"FORGED","Title","","1",30,UUID.randomUUID().toString(),UUID.randomUUID()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).satisfies(ex->assertThat(((org.springframework.web.server.ResponseStatusException)ex).getStatusCode().value()).isEqualTo(404));
        for(String invalid:new String[]{"0","-1","1e3","1.0000001","1000000.000001","NaN","1,25","+1"}) {
            assertThatIllegalArgumentException().isThrownBy(()->invoices.create(user,store,"BAD","Title","",invalid,30,UUID.randomUUID().toString(),UUID.randomUUID()));
        }
        var ownerCookie=sessionCookie(authenticatedSession(user).getId());var otherCookie=sessionCookie(authenticatedSession(other).getId());
        String invoicePath="/app/invoices/"+invoice.id();
        db.update("UPDATE merchants SET timezone='America/New_York' WHERE owner_user_id=?",user);
        String displayedCreated = new com.keirogrid.platform.web.DisplayTimeAdvice.DisplayTime(java.time.ZoneId.of("America/New_York")).format(invoice.createdAt());
        mvc.perform(get(invoicePath).cookie(ownerCookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;demo&lt;/script&gt;")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(displayedCreated)));
        mvc.perform(get(invoicePath).cookie(otherCookie)).andExpect(status().isNotFound());
        snapshot("invoice-list",mvc.perform(get("/app/invoices").cookie(ownerCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        snapshot("invoice-form",mvc.perform(get("/app/invoices/new").cookie(ownerCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        snapshot("invoice-details",mvc.perform(get(invoicePath).cookie(ownerCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        snapshot("checkout",mvc.perform(get(pathFor(invoice))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        mvc.perform(get("/app/integration").cookie(ownerCookie)).andExpect(status().isOk());
        mvc.perform(get("/app/invoices").param("size","101").cookie(ownerCookie)).andExpect(status().isBadRequest());
        for(String invalid:new String[]{"prefix\0suffix","\">\0<script>alert(1)</script>","search\u001ftext"}){
            mvc.perform(get("/app/invoices").param("order",invalid).cookie(ownerCookie)).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/app/invoices").param("order","\"><script>alert(1)</script>").cookie(ownerCookie))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("\"><script>alert(1)</script>"))));
        mvc.perform(get("/app/invoices").param("order","' OR 1=1 --").cookie(ownerCookie)).andExpect(status().isOk());
        String path=java.net.URI.create(invoice.checkoutUrl()).getPath();
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(user.toString()))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(account[0]))));
        String json=mvc.perform(get(path+"/status")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.mode").value("DEMO")).andExpect(jsonPath("$.amount").value("25.500000"))
                .andExpect(jsonPath("$.id").doesNotExist()).andExpect(jsonPath("$.merchantId").doesNotExist()).andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContain(account[0],invoice.id().toString(),"public_token","nonce","checkoutUrl");
        assertThat(invoices.get(user,invoice.id()).events()).hasSize(1); // GET is read only.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)).andExpect(status().isForbidden());
        mvc.perform(get("/pay/invalid")).andExpect(status().isNotFound());
        var submission=formPost("/app/invoices/new",ownerCookie).with(request->{request.setRequestURI("/app/invoices");return request;})
                .param("store",store.toString()).param("orderId","FORM-ORDER").param("title","Browser invoice").param("description","")
                .param("amount","1.25").param("minutes","30").param("submissionKey",UUID.randomUUID().toString()).param("mode","LIVE").param("merchantId",merchants.profile(other).id().toString());
        String location=mvc.perform(submission).andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        mvc.perform(submission).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(location));
        mvc.perform(get(location).cookie(ownerCookie)).andExpect(status().isOk());
        assertThat(db.queryForObject("SELECT mode FROM invoices WHERE merchant_id=? AND external_order_id='FORM-ORDER'",String.class,merchant)).isEqualTo("DEMO");
        for(int attempt=0;attempt<30;attempt++) mvc.perform(get(path+"/status").with(request->{request.setRemoteAddr("198.51.100.55");return request;})).andExpect(status().isOk());
        mvc.perform(get(path+"/status").with(request->{request.setRemoteAddr("198.51.100.55");return request;}))
                .andExpect(status().isTooManyRequests()).andExpect(header().string("Retry-After","60"));
    }

    @Test @Order(23)
    void demoWorkerResumesDurableJobsAndTerminalStatesNeverChange() throws Exception {
        UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,createAccount("invoice-worker")[0]);
        UUID store=merchants.createStore(user,"Worker store","","","support@example.com",UUID.randomUUID());
        UUID merchant=merchants.profile(user).id();
        var paid=invoices.create(user,store,"PAID","Success","","10",5,UUID.randomUUID().toString(),UUID.randomUUID());
        invoices.simulate(user,paid.id(),"PAID",paid.version(),UUID.randomUUID());
        assertThat(invoices.get(user,paid.id()).status()).isEqualTo("PENDING");
        assertThatThrownBy(()->invoices.cancel(user,paid.id(),2,UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        invoices.simulate(user,paid.id(),"PAID",1,UUID.randomUUID());
        assertThat(invoices.get(user,paid.id()).events()).hasSize(2);
        invoiceClock.advance(301); // OPEN expiry must not expire PENDING.
        db.update("UPDATE demo_jobs SET status='CLAIMED',lease_until=?,lease_owner=?,attempts=1 WHERE invoice_id=?",invoiceClock.instant().minusSeconds(1).atOffset(java.time.ZoneOffset.UTC),UUID.randomUUID(),paid.id());
        assertThat(demo.processDue()).isPositive();
        assertThat(invoices.get(user,paid.id()).status()).isEqualTo("PAID");
        assertThat(invoices.get(user,paid.id()).events()).hasSize(3);
        invoices.simulate(user,paid.id(),"PAID",1,UUID.randomUUID());demo.processDue();
        assertThat(invoices.get(user,paid.id()).events()).hasSize(3);
        assertThat(db.queryForObject("SELECT status FROM demo_jobs WHERE invoice_id=?",String.class,paid.id())).isEqualTo("COMPLETED");
        var failed=invoices.create(user,store,"FAILED","Failure","","3",5,UUID.randomUUID().toString(),UUID.randomUUID());
        invoices.simulate(user,failed.id(),"FAILED",1,UUID.randomUUID());invoiceClock.advance(6);demo.processDue();
        assertThat(invoices.get(user,failed.id()).status()).isEqualTo("FAILED");
        var cancelled=invoices.create(user,store,"CANCELLED","Cancel","","2",5,UUID.randomUUID().toString(),UUID.randomUUID());
        invoices.cancel(user,cancelled.id(),1,UUID.randomUUID());invoices.cancel(user,cancelled.id(),1,UUID.randomUUID());
        assertThat(invoices.get(user,cancelled.id()).events()).hasSize(2);
        var expired=invoices.create(user,store,"EXPIRED","Expiry","","1",5,UUID.randomUUID().toString(),UUID.randomUUID());
        invoiceClock.advance(301);demo.processDue();
        assertThat(invoices.get(user,expired.id()).status()).isEqualTo("EXPIRED");
        assertThatThrownBy(()->invoices.simulate(user,expired.id(),"PAID",1,UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var statistics=invoices.list(user,null,"","","","","created-desc",0,20);
        assertThat(statistics.total()).isEqualTo(4);assertThat(statistics.paid()).isEqualByComparingTo("10");
        assertThat(invoices.list(user,null,"PAID","","","","created-desc",0,20).total()).isEqualTo(1);
        try(var connection=runtime();var statement=connection.createStatement()) {
            statement.execute("SET search_path TO keirogrid");
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->statement.execute("UPDATE invoices SET status='OPEN',version=version+1 WHERE id='"+paid.id()+"'"))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("23514"));
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->statement.execute("UPDATE invoices SET amount=20,version=version+1 WHERE id='"+paid.id()+"'"))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("23514"));
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->statement.execute("DELETE FROM invoices WHERE merchant_id='"+merchant+"'"))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("42501"));
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->statement.execute("UPDATE invoice_events SET new_status='OPEN'"))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("42501"));
        }
    }

    @Test @Order(24)
    void administrationRequiresRealMfaAndFreshFactorsAndNeverExposesSecrets() throws Exception {
        String[] account=createAccount("admin-console");
        UUID adminId=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        db.update("UPDATE users SET global_role='ADMIN' WHERE id=?",adminId);
        var noMfaCookie=sessionCookie(authenticatedSession(adminId).getId());
        mvc.perform(get("/admin").cookie(noMfaCookie)).andExpect(status().isForbidden());
        var setup=mfa.beginSetup(identity.byId(adminId),account[1],"console-enroll",UUID.randomUUID());
        var codes=mfa.confirmSetup(identity.byId(adminId),setup.token(),totp(setup.secret(),java.time.Instant.now().minusSeconds(30)),"console-enroll",UUID.randomUUID());
        assertThat(codes).hasSize(10);
        var adminCookie=sessionCookie(authenticatedSession(adminId).getId());
        String[] targetAccount=createAccount("admin-target");
        UUID target=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,targetAccount[0]);
        var victimSession=authenticatedSession(target);var victimCookie=sessionCookie(victimSession.getId());
        UUID store=merchants.createStore(target,"Target read only","","","support@example.com",UUID.randomUUID());
        mvc.perform(get("/admin").cookie(victimCookie)).andExpect(status().isForbidden());
        assertThatThrownBy(()->administration.overview(target)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        for(String path:new String[]{"/admin","/admin/users","/admin/users/"+target,"/admin/audit","/admin/jobs","/admin/stores","/admin/system"}) {
            String html=mvc.perform(get(path).cookie(adminCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            snapshot(path.contains(target.toString())?"admin-user":path.replace('/','-').substring(1),html);
            assertThat(html).doesNotContain("$argon2",setup.secret(),"encrypted_secret","encrypted_payload",codes.getFirst());
        }
        mvc.perform(get("/app/stores/"+store).cookie(adminCookie)).andExpect(status().isForbidden()); // Administrative and merchant operations are separated.
        mvc.perform(get("/admin/users").param("query","invalid\0search").cookie(adminCookie)).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/users").param("query","' OR 1=1 --").cookie(adminCookie)).andExpect(status().isOk());
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events WHERE actor_id=? AND target_id=? AND action='ADMIN_USER_VIEWED'",Long.class,adminId,target)).isEqualTo(1);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/admin/users/"+target+"/status").cookie(adminCookie).param("status","BLOCKED")).andExpect(status().isForbidden());
        assertThatThrownBy(()->administration.status(adminId,target,"BLOCKED",1,"Security check","incorrect",codes.getFirst(),"console-stepup",UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(identity.byId(target).status()).isEqualTo("ACTIVE");
        assertThatThrownBy(()->administration.status(adminId,adminId,"BLOCKED",2,"Self block",account[1],codes.getFirst(),"console-stepup",UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var blocked=formPost("/admin/users/"+target,adminCookie).with(request->{request.setRequestURI("/admin/users/"+target+"/status");return request;})
                .param("status","BLOCKED").param("version","1").param("reason","<script>Blocked for review</script>").param("password",account[1]).param("code",codes.get(1));
        mvc.perform(blocked).andExpect(status().is3xxRedirection());
        assertThat(identity.byId(target).status()).isEqualTo("BLOCKED");assertThat(identity.byId(target).version()).isEqualTo(2);
        assertThat(sessions.findById(victimSession.getId())).isNull();
        mvc.perform(get("/app").cookie(victimCookie)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/users/"+target).cookie(adminCookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("&lt;script&gt;Blocked for review&lt;/script&gt;")));
        administration.status(adminId,target,"ACTIVE",2,"Review complete",account[1],codes.get(2),"console-stepup",UUID.randomUUID());
        assertThat(identity.byId(target).status()).isEqualTo("ACTIVE");assertThat(identity.byId(target).version()).isEqualTo(3);
        var pending=invoices.create(target,store,"ADMIN-RETRY","Resumable","","1",5,UUID.randomUUID().toString(),UUID.randomUUID());
        invoices.simulate(target,pending.id(),"PAID",1,UUID.randomUUID());
        db.update("UPDATE demo_jobs SET status='FAILED',last_error_code='TEST_FAILURE' WHERE invoice_id=?",pending.id());
        UUID job=db.queryForObject("SELECT id FROM demo_jobs WHERE invoice_id=?",UUID.class,pending.id());
        administration.retryDemo(adminId,job,"Retry after recovery",account[1],codes.get(3),"console-stepup",UUID.randomUUID());
        demo.processDue();
        assertThat(invoices.get(target,pending.id()).status()).isEqualTo("PAID");
        assertThat(invoices.get(target,pending.id()).events()).hasSize(3);
        assertThatThrownBy(()->administration.retryDemo(adminId,job,"Do not duplicate",account[1],codes.get(4),"console-stepup",UUID.randomUUID())).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(db.queryForObject("SELECT count(*) FROM admin_actions WHERE actor_id=?",Long.class,adminId)).isEqualTo(3);
    }

    @Test @Order(25)
    void concurrentCancelAndSimulationProduceOneConsistentHistory() throws Exception {
        UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,createAccount("invoice-race")[0]);
        UUID store=merchants.createStore(user,"Concurrent store","","","support@example.com",UUID.randomUUID());
        var invoice=invoices.create(user,store,"RACE","Concurrent actions","","1",5,UUID.randomUUID().toString(),UUID.randomUUID());
        java.util.concurrent.Callable<Boolean> cancel=()->{
            try{invoices.cancel(user,invoice.id(),1,UUID.randomUUID());return true;}
            catch(org.springframework.web.server.ResponseStatusException ex){assertThat(ex.getStatusCode().value()).isEqualTo(409);return false;}
        };
        java.util.concurrent.Callable<Boolean> simulate=()->{
            try{invoices.simulate(user,invoice.id(),"PAID",1,UUID.randomUUID());return true;}
            catch(org.springframework.web.server.ResponseStatusException ex){assertThat(ex.getStatusCode().value()).isEqualTo(409);return false;}
        };
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(cancel);var b=pool.submit(simulate);
            assertThat(java.util.List.of(a.get(),b.get())).containsExactlyInAnyOrder(true,false);
        }
        var result=invoices.get(user,invoice.id());
        assertThat(result.status()).isIn("CANCELLED","PENDING");assertThat(result.events()).hasSize(2);
        invoiceClock.advance(301);demo.processDue();
        result=invoices.get(user,invoice.id());assertThat(result.status()).isIn("CANCELLED","PAID");
        assertThat(result.events()).hasSize(result.status().equals("CANCELLED")?2:3);
    }

    @Test @Order(26)
    void passwordChangeNeedsFreshFactorsRetainsMfaRevokesSessionsAndScopesSecurityJournal() throws Exception {
        String[] account=createAccount("password-settings");
        UUID id=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,account[0]);
        var setup=mfa.beginSetup(identity.byId(id),account[1],"settings-mfa",UUID.randomUUID());
        var codes=mfa.confirmSetup(identity.byId(id),setup.token(),totp(setup.secret(),java.time.Instant.now().minusSeconds(30)),"settings-mfa",UUID.randomUUID());
        var session=authenticatedSession(id);var cookie=sessionCookie(session.getId());
        String otherEmail=createAccount("password-settings-other")[0];
        UUID other=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,otherEmail);
        UUID foreignRequest=UUID.randomUUID();identity.recordSessionRevocation(other,false,foreignRequest);
        var page=mvc.perform(get("/app/security").cookie(cookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain(otherEmail,"$argon2",setup.secret(),codes.getFirst());
        assertThat(accountSecurity.events(id,0)).noneMatch(event->event.action().equals("SESSION_REVOKED"));
        String replacement="A fresh different password phrase 961!";
        var user=identity.byId(id);
        assertThat(accountSecurity.changePassword(user,"incorrect",codes.getFirst(),replacement,replacement,"settings-stepup",UUID.randomUUID())).isFalse();
        assertThat(accountSecurity.changePassword(user,account[1],"invalid-code",replacement,replacement,"settings-stepup",UUID.randomUUID())).isFalse();
        assertThat(identity.byId(id).version()).isEqualTo(2);
        var failed=mvc.perform(formPost("/app/security",cookie).with(request->{request.setRequestURI("/app/security/password");return request;})
                .param("currentPassword",account[1]).param("code",codes.getFirst()).param("password","short").param("passwordConfirmation","short"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(failed).doesNotContain(account[1],codes.getFirst());
        mvc.perform(formPost("/app/security",cookie).with(request->{request.setRequestURI("/app/security/password");return request;})
                .param("currentPassword",account[1]).param("code",codes.getFirst()).param("password",replacement).param("passwordConfirmation",replacement))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/login?completed"));
        assertThat(identity.byId(id).version()).isEqualTo(3);assertThat(identity.byId(id).mfa()).isTrue();
        assertThat(sessions.findById(session.getId())).isNull();
        mvc.perform(get("/app").cookie(cookie)).andExpect(status().isForbidden());
        assertThat(identity.authenticatePassword(account[0],account[1],"settings-old-password",UUID.randomUUID())).isNull();
        var login=mvc.perform(formPost("/auth/login").param("email",account[0]).param("password",replacement))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/auth/mfa")).andReturn().getResponse();
        var partial=login.getCookie("__Host-keirogrid-session");
        mvc.perform(get("/app").cookie(partial)).andExpect(status().isForbidden());
        mvc.perform(formPost("/auth/mfa",partial).param("code",codes.get(1))).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/app"));
        assertThat(accountSecurity.events(id,0)).anyMatch(event->event.action().equals("PASSWORD_CHANGED"));
        assertThat(db.queryForObject("SELECT count(*) FROM mail_jobs WHERE user_id=? AND template_code='PASSWORD_CHANGED'",Long.class,id)).isEqualTo(1);
    }

    @Test @Order(27)
    void retentionRequiresOperatorPrivilegesAndPreservesLiveAndUnresolvedData() throws Exception {
        UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,createAccount("retention")[0]);
        UUID store=merchants.createStore(user,"Retention store","","","support@example.com",UUID.randomUUID());
        UUID merchant=merchants.profile(user).id();
        UUID oldAudit=UUID.randomUUID(),currentAudit=UUID.randomUUID();
        db.update("INSERT INTO audit_events(id,occurred_at,action,target_type,result,request_id) VALUES (?,now()-interval '100 days','RETENTION_TEST','SYSTEM','SUCCESS',?)",oldAudit,UUID.randomUUID());
        db.update("INSERT INTO audit_events(id,occurred_at,action,target_type,result,request_id) VALUES (?,now(),'RETENTION_TEST','SYSTEM','SUCCESS',?)",currentAudit,UUID.randomUUID());
        UUID registration=UUID.randomUUID(),token=UUID.randomUUID(),job=UUID.randomUUID();
        String email="expired-"+UUID.randomUUID()+"@example.invalid";
        db.update("INSERT INTO registration_requests(id,email_original,email_normalized,generation,last_sent_at,expires_at,created_at) VALUES (?,?,?,1,now()-interval '9 days',now()-interval '8 days',now()-interval '9 days')",registration,email,email);
        db.update("INSERT INTO auth_tokens(id,registration_id,purpose,token_hash,generation,expires_at,created_at) VALUES (?,?,'REGISTRATION',?,1,now()-interval '8 days',now()-interval '9 days')",token,registration,com.keirogrid.identity.domain.ActionToken.generate().digest());
        db.update("INSERT INTO mail_jobs(id,token_id,template_code,dedup_key,status,expires_at,created_at) VALUES (?,?,'REGISTRATION',?,'SENT',now()-interval '8 days',now()-interval '9 days')",job,token,"retention:"+token);
        UUID oldPaid=UUID.randomUUID(),oldPending=UUID.randomUUID();
        for(UUID id:java.util.List.of(oldPaid,oldPending)) {
            var raw=com.keirogrid.identity.domain.ActionToken.generate();
            var payload=secrets.cipher().encrypt("INVOICE_TOKEN",id,raw.value().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            db.update("INSERT INTO invoices(id,merchant_id,store_id,external_order_id,title,amount,status,expires_at,public_token_hash,encrypted_public_token,token_nonce,token_key_id,created_at,updated_at) VALUES (?,?,?,?,'Retention test',1,?,now()-interval '100 days',?,?,?,?,now()-interval '101 days',now()-interval '100 days')",id,merchant,store,id.toString(),id.equals(oldPaid)?"PAID":"PENDING",raw.digest(),payload.ciphertext(),payload.nonce(),payload.keyId());
            db.update("INSERT INTO invoice_events(id,invoice_id,merchant_id,event_id,event_type,old_status,new_status,occurred_at,version_after) VALUES (?,?,?,?,'CREATED',NULL,?,now()-interval '101 days',1)",UUID.randomUUID(),id,merchant,UUID.randomUUID(),id.equals(oldPaid)?"PAID":"PENDING");
        }
        try(var connection=runtime()) {
            assertThatExceptionOfType(SQLException.class).isThrownBy(()->com.keirogrid.platform.persistence.RetentionMaintenance.runBatch(connection))
                    .satisfies(ex->assertThat(ex.getSQLState()).isEqualTo("42501"));
        }
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events WHERE id=?",Long.class,oldAudit)).isEqualTo(1);
        try(var connection=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"keirogrid_migrator",MIGRATOR_PASSWORD)) {
            assertThat(com.keirogrid.platform.persistence.RetentionMaintenance.runBatch(connection)).isPositive();
        }
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events WHERE id=?",Long.class,oldAudit)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events WHERE id=?",Long.class,currentAudit)).isEqualTo(1);
        assertThat(db.queryForObject("SELECT count(*) FROM auth_tokens WHERE id=?",Long.class,token)).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM registration_requests WHERE id=?",Long.class,registration)).isZero();
        assertThat(db.queryForObject("SELECT token_id FROM mail_jobs WHERE id=?",UUID.class,job)).isNull();
        assertThat(db.queryForObject("SELECT count(*) FROM invoices WHERE id=?",Long.class,oldPaid)).isZero();
        assertThat(db.queryForObject("SELECT status FROM invoices WHERE id=?",String.class,oldPending)).isEqualTo("PENDING");
        assertThat(identity.byId(user).status()).isEqualTo("ACTIVE");
    }

    @Test @Order(90) @org.junit.jupiter.api.Tag("performance") @org.junit.jupiter.api.Timeout(780)
    void loadTenThousandInvoicesWithTwentyConcurrentOwners() throws Exception {
        int durationSeconds=Integer.getInteger("keirogrid.load.durationSeconds",0);
        if(durationSeconds!=0 && durationSeconds!=600)throw new IllegalArgumentException("Use the short measurement or the controlled 600-second run");
        String prefix="LOAD-"+UUID.randomUUID();
        var owners=new java.util.ArrayList<LoadOwner>();
        for(int index=0;index<20;index++) {
            UUID user=db.queryForObject("SELECT id FROM users WHERE email_normalized=?",UUID.class,createAccount("load-"+index)[0]);
            UUID store=merchants.createStore(user,"Load store "+index,"","","support@example.com",UUID.randomUUID());
            owners.add(new LoadOwner(user,merchants.profile(user).id(),store,sessionCookie(authenticatedSession(user).getId()).getValue()));
        }
        var rows=new java.util.ArrayList<Object[]>();
        var created=invoiceClock.instant().atOffset(java.time.ZoneOffset.UTC);
        for(int index=0;index<10000;index++) {
            var owner=owners.get(index%owners.size());UUID id=UUID.randomUUID();var token=com.keirogrid.identity.domain.ActionToken.generate();
            var cipher=secrets.cipher().encrypt("INVOICE_TOKEN",id,token.value().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            rows.add(new Object[]{id,owner.merchant,owner.store,prefix+"-"+index,token.digest(),cipher.ciphertext(),cipher.nonce(),cipher.keyId(),created,created.plusMinutes(30),created});
        }
        db.batchUpdate("INSERT INTO invoices(id,merchant_id,store_id,external_order_id,title,amount,public_token_hash,encrypted_public_token,token_nonce,token_key_id,created_at,expires_at,updated_at) VALUES (?,?,?,?,'Load fixture',1,?,?,?,?,?,?,?)",rows);
        db.update("INSERT INTO invoice_events(id,invoice_id,merchant_id,event_id,event_type,new_status,occurred_at,version_after) SELECT gen_random_uuid(),id,merchant_id,gen_random_uuid(),'CREATED','OPEN',created_at,1 FROM invoices WHERE external_order_id LIKE ?",prefix+"-%");
        assertThat(db.queryForObject("SELECT count(*) FROM invoices WHERE external_order_id LIKE ?",Long.class,prefix+"-%")).isEqualTo(10000);
        boolean containerPerformance=Boolean.getBoolean("keirogrid.load.container");
        var dockerInfo=org.testcontainers.DockerClientFactory.instance().client().infoCmd().exec();
        boolean referenceHardware=containerPerformance && dockerInfo.getNCPU()==4
                && dockerInfo.getMemTotal()>=7500L*1048576 && dockerInfo.getMemTotal()<=8500L*1048576
                && Boolean.getBoolean("keirogrid.load.ssdVerified");
        if(Boolean.getBoolean("keirogrid.load.requireReferenceHardware"))assertThat(referenceHardware).as("4 vCPU, 8 GiB Docker VM and verified SSD required").isTrue();
        try(var runtime=containerPerformance?performanceRuntime():null) {
        int port=runtime==null?environment.getRequiredProperty("local.server.port",Integer.class):runtime.getMappedPort(8080);
        var readTimes=new java.util.concurrent.ConcurrentLinkedQueue<Long>();var createTimes=new java.util.concurrent.ConcurrentLinkedQueue<Long>();
        var errors=new java.util.concurrent.atomic.AtomicInteger();
        var measuredStart=new java.util.concurrent.atomic.AtomicLong();
        var ready=new java.util.concurrent.CyclicBarrier(20,()->measuredStart.set(System.nanoTime()));
        try(var client=java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).version(java.net.http.HttpClient.Version.HTTP_1_1).build();var pool=java.util.concurrent.Executors.newFixedThreadPool(20)) {
            var tasks=new java.util.ArrayList<java.util.concurrent.Callable<Void>>();
            for(var owner:owners)tasks.add(()->{
                String session="__Host-keirogrid-session="+owner.cookie;
                java.net.URI list=java.net.URI.create("http://127.0.0.1:"+port+"/app/invoices");
                for(int count=0;count<23;count++) {
                    long start=System.nanoTime();
                    var response=client.send(java.net.http.HttpRequest.newBuilder(list).timeout(java.time.Duration.ofSeconds(10)).header("Cookie",session).GET().build(),java.net.http.HttpResponse.BodyHandlers.discarding());
                    if(count>=3)readTimes.add(System.nanoTime()-start);
                    if(response.statusCode()!=200)errors.incrementAndGet();
                }
                return null;
            });
            for(var future:pool.invokeAll(tasks))future.get();
            assertThat(errors.get()).as("warmup responses").isZero();
            tasks.clear();
            for(var owner:owners)tasks.add(()->{
                String session="__Host-keirogrid-session="+owner.cookie;
                var form=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/app/invoices/new")).header("Cookie",session).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
                if(form.statusCode()!=200){errors.incrementAndGet();return null;}
                var token=java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(form.body());
                if(!token.find())throw new IllegalStateException("Load form missing CSRF");
                String csrf=token.group(1);
                String cookie=form.headers().allValues("set-cookie").stream().filter(value->value.startsWith("__Host-keirogrid-csrf=")).findFirst().orElseThrow().split(";",2)[0];
                ready.await(30,java.util.concurrent.TimeUnit.SECONDS);
                for(int count=0;durationSeconds==0 ? count<5 : System.nanoTime()-measuredStart.get()<java.util.concurrent.TimeUnit.SECONDS.toNanos(durationSeconds);count++) {
                    long iterationStart=System.nanoTime();
                    var fields=java.util.Map.of("_csrf",csrf,"store",owner.store.toString(),"orderId",prefix+"-CREATE-"+owner.user+"-"+count,"title","Measured create","description","","amount","1.250000","minutes","30","submissionKey",UUID.randomUUID().toString());
                    String body=fields.entrySet().stream().map(entry->java.net.URLEncoder.encode(entry.getKey(),java.nio.charset.StandardCharsets.UTF_8)+"="+java.net.URLEncoder.encode(entry.getValue(),java.nio.charset.StandardCharsets.UTF_8)).collect(java.util.stream.Collectors.joining("&"));
                    long start=System.nanoTime();
                    var response=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/app/invoices")).timeout(java.time.Duration.ofSeconds(10)).header("Cookie",session+"; "+cookie).header("Content-Type","application/x-www-form-urlencoded").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),java.net.http.HttpResponse.BodyHandlers.discarding());
                    createTimes.add(System.nanoTime()-start);if(response.statusCode()!=302)errors.incrementAndGet();
                    if(durationSeconds>0){
                        for(int read=0;read<4;read++){
                            long readStart=System.nanoTime();
                            var readResponse=client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:"+port+"/app/invoices")).timeout(java.time.Duration.ofSeconds(10)).header("Cookie",session).GET().build(),java.net.http.HttpResponse.BodyHandlers.discarding());
                            readTimes.add(System.nanoTime()-readStart);if(readResponse.statusCode()!=200)errors.incrementAndGet();
                        }
                        // At most 20 creates/minute/owner: stay below the real 30/minute limiter.
                        long pause=java.util.concurrent.TimeUnit.SECONDS.toNanos(3)-(System.nanoTime()-iterationStart);
                        if(pause>0)java.util.concurrent.TimeUnit.NANOSECONDS.sleep(pause);
                    }
                }
                return null;
            });
            for(var future:pool.invokeAll(tasks))future.get();
        }
        double reads=p95(readTimes),creates=p95(createTimes);
        String result=String.format(java.util.Locale.ROOT,"""
                {"scope":"%s; excludes Caddy/TLS", "seedInvoices":10000,
                "concurrency":20,"measuredReads":%d,"measuredCreates":%d,"unexpectedResponses":%d,
                "readP95Ms":%.3f,"createP95Ms":%.3f,"readTargetMs":500,"createTargetMs":800,
                "requestedDurationSeconds":%d,"measuredDurationSeconds":%.3f,
                "clientJvmAvailableProcessors":%d,"clientJvmMaxHeapMiB":%d,"dockerVcpu":%d,"dockerMemoryMiB":%d,
                "serverContainer":%s,"serverCpuLimit":%s,"serverMemoryLimitMiB":%s,"acceptanceHardwareVerified":%s}
                """,containerPerformance?"container backend HTTP with real PostgreSQL and Redis":"host backend HTTP with real PostgreSQL and Redis",
                readTimes.size(),createTimes.size(),errors.get(),reads,creates,durationSeconds,(System.nanoTime()-measuredStart.get())/1000000000.0,
                Runtime.getRuntime().availableProcessors(),Runtime.getRuntime().maxMemory()/1048576,dockerInfo.getNCPU(),dockerInfo.getMemTotal()/1048576,
                containerPerformance,containerPerformance?"2":"null",containerPerformance?"768":"null",referenceHardware);
        String resultName=containerPerformance?(durationSeconds==0?"load-container-result.json":"load-10min-container-result.json"):(durationSeconds==0?"load-result.json":"load-10min-result.json");
        java.nio.file.Files.writeString(Path.of(".tools",resultName),result);
        System.out.println("Load measurement: "+result);
        if(durationSeconds==0){assertThat(readTimes).hasSize(400);assertThat(createTimes).hasSize(100);}
        else {assertThat(readTimes.size()).isGreaterThan(400);assertThat(createTimes.size()).isGreaterThan(100);}
        assertThat(errors.get()).isZero();
        if(durationSeconds==600){assertThat(reads).as("read p95 ms").isLessThanOrEqualTo(500);assertThat(creates).as("create p95 ms").isLessThanOrEqualTo(800);}
        }
    }
    private GenericContainer<?> performanceRuntime() {
        for(int attempt=0;attempt<3;attempt++) {
        var runtime=new GenericContainer<>(DockerImageName.parse("keirogrid:0.1.0"))
                .withEnv("SPRING_PROFILES_ACTIVE","local")
                .withEnv("PUBLIC_BASE_URL","https://localhost")
                .withEnv("SERVER_ADDRESS","0.0.0.0")
                .withEnv("DB_HOST",containerAddress(POSTGRES)).withEnv("DB_PORT","5432")
                .withEnv("REDIS_HOST",containerAddress(REDIS)).withEnv("REDIS_PORT","6379")
                .withEnv("SPRING_SESSION_DATA_REDIS_NAMESPACE","kg:integration:session")
                .withEnv("SMTP_HOST",containerAddress(MAILPIT)).withEnv("SMTP_PORT","1025")
                // Ephemeral test credentials only: avoid Windows Desktop bind-mount transport failures.
                .withEnv("DB_PASSWORD",RUNTIME_PASSWORD).withEnv("REDIS_PASSWORD",REDIS_PASSWORD)
                .withEnv("LOAD_IDENTITY_KEYS",performanceIdentityKeys()).withEnv("IDENTITY_KEYS_FILE","/tmp/identity.keys")
                .withExposedPorts(8080)
                .withCreateContainerCmdModifier(command->{
                    command.withEntrypoint("/bin/sh","-ec","umask 077; printf '%s' \"$LOAD_IDENTITY_KEYS\" > /tmp/identity.keys; unset LOAD_IDENTITY_KEYS; exec java -XX:MaxRAMPercentage=70 -Djava.io.tmpdir=/tmp -jar /app/app.jar");
                    command.getHostConfig()
                        .withMemory(768L*1048576).withNanoCPUs(2000000000L).withReadonlyRootfs(true)
                        .withCapDrop(com.github.dockerjava.api.model.Capability.ALL)
                        .withSecurityOpts(java.util.List.of("no-new-privileges:true"))
                        .withTmpFs(java.util.Map.of("/tmp","rw,noexec,nosuid,size=64m"));})
                .waitingFor(org.testcontainers.containers.wait.strategy.Wait.forHttp("/").forStatusCode(200)
                        .withStartupTimeout(java.time.Duration.ofMinutes(3)));
        try {runtime.start();return runtime;} catch(RuntimeException ex){
            runtime.close();
            boolean transport=false;
            for(Throwable cause=ex;cause!=null;cause=cause.getCause())if(cause instanceof java.io.IOException)transport=true;
            if(!transport || attempt==2)throw ex;
        }
        }
        throw new IllegalStateException("Docker transport retry exhausted");
    }
    private static String containerAddress(GenericContainer<?> container) {
        return container.getContainerInfo().getNetworkSettings().getNetworks().get("bridge").getIpAddress();
    }
    private static String performanceIdentityKeys() {
        try {
            return java.nio.file.Files.readString(IDENTITY_KEYS);
        } catch(java.io.IOException ex){throw new IllegalStateException("Cannot prepare ephemeral load secret",ex);}
    }
    private record LoadOwner(UUID user,UUID merchant,UUID store,String cookie) {}
    private static double p95(java.util.Collection<Long> values){var sorted=values.stream().sorted().toList();return sorted.get((int)Math.ceil(sorted.size()*.95)-1)/1000000.0;}

    private static String pathFor(com.keirogrid.invoice.ProcessingGateway.Invoice invoice){return java.net.URI.create(invoice.checkoutUrl()).getPath();}
    private static void snapshot(String name,String html) throws java.io.IOException {
        Path directory=Path.of(".tools","ui-preview");java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.writeString(directory.resolve(name+".html"),html);
    }

    private java.util.Map<String,Object> emailJob(UUID user,String target,String purpose) {
        return db.queryForMap("SELECT j.* FROM mail_jobs j JOIN auth_tokens t ON t.id=j.token_id JOIN email_change_requests e ON e.id=t.email_change_request_id WHERE e.user_id=? AND e.new_email_normalized=? AND t.purpose=?",user,target,purpose);
    }

    private static String totp(String secret,java.time.Instant time) throws java.security.InvalidKeyException {
        var generator=new com.eatthepath.otp.TimeBasedOneTimePasswordGenerator();
        return generator.generateOneTimePasswordString(new javax.crypto.spec.SecretKeySpec(
                org.bouncycastle.util.encoders.Base32.decode(secret),generator.getAlgorithm()),time,java.util.Locale.ROOT);
    }

    @Test @Order(25)
    void supportConversationIsPrivateEscapedAndAdminHasOnlyAdministrativeNavigation() throws Exception {
        var ownerAccount = createAccount("support-owner");
        var otherAccount = createAccount("support-other");
        var adminAccount = createAccount("support-operator");
        UUID owner = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, ownerAccount[0]);
        UUID other = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, otherAccount[0]);
        UUID operator = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, adminAccount[0]);
        db.update("UPDATE users SET global_role='ADMIN' WHERE id=?", operator);
        var setup = mfa.beginSetup(identity.byId(operator), adminAccount[1], "support-enroll", UUID.randomUUID());
        var recovery = mfa.confirmSetup(identity.byId(operator), setup.token(),
                totp(setup.secret(), java.time.Instant.now().minusSeconds(30)), "support-enroll", UUID.randomUUID());
        var partial = mvc.perform(formPost("/auth/login").param("email", adminAccount[0]).param("password", adminAccount[1]))
                .andExpect(redirectedUrl("/auth/mfa")).andReturn().getResponse().getCookie("__Host-keirogrid-session");
        var adminCookie = mvc.perform(formPost("/auth/mfa", partial).param("code", recovery.getFirst()))
                .andExpect(redirectedUrl("/admin")).andReturn().getResponse().getCookie("__Host-keirogrid-session");
        assertThat(adminCookie).isNotNull();
        var ownerCookie = sessionCookie(authenticatedSession(owner).getId());
        var otherCookie = sessionCookie(authenticatedSession(other).getId());
        mvc.perform(get("/app").cookie(adminCookie)).andExpect(redirectedUrl("/admin"));
        String adminHtml = mvc.perform(get("/admin").cookie(adminCookie)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(adminHtml).contains("href=\"/admin/support\"", "href=\"/app/security\"")
                .doesNotContain("href=\"/app/stores\"", "href=\"/app/invoices\"", "href=\"/app/profile\"", "href=\"/app/integration\"");
        snapshot("support-admin-dashboard", adminHtml);
        for (String path : new String[] {"/app/stores", "/app/stores/new", "/app/invoices", "/app/invoices/new", "/app/integration", "/app/profile", "/app/support"}) {
            mvc.perform(get(path).cookie(adminCookie)).andExpect(status().isForbidden());
        }
        mvc.perform(formPost("/admin", adminCookie).with(request -> {request.setRequestURI("/app/stores"); return request;})
                .param("name", "Forbidden admin store")).andExpect(status().isForbidden());
        mvc.perform(get("/admin/support").cookie(ownerCookie)).andExpect(status().isForbidden());
        mvc.perform(get("/app/support")).andExpect(status().isForbidden());
        snapshot("support-client-form", mvc.perform(get("/app/support/new").cookie(ownerCookie)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String subject = "Жалоба: <script>unsafe</script>";
        String body = "Проверка сообщения <img src=x onerror=alert(1)>\nОписание ситуации.";
        var creation = mvc.perform(formPost("/app/support/new", ownerCookie).with(request -> {
                    request.setRequestURI("/app/support"); return request;
                }).param("subject", subject).param("category", "COMPLAINT").param("body", body)
                .param("ownerId", other.toString()).param("fromSupport", "true").param("status", "RESOLVED"))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        String path = creation.getRedirectedUrl();
        assertThat(path).startsWith("/app/support/");
        UUID id = UUID.fromString(path.substring("/app/support/".length()));
        assertThat(db.queryForObject("SELECT owner_id FROM support_tickets WHERE id=?", UUID.class, id)).isEqualTo(owner);
        assertThat(db.queryForObject("SELECT from_support FROM support_messages WHERE ticket_id=?", Boolean.class, id)).isFalse();
        var page = mvc.perform(get(path).cookie(ownerCookie)).andExpect(status().isOk()).andReturn().getResponse();
        assertThat(page.getContentAsString()).contains("&lt;script&gt;unsafe&lt;/script&gt;", "&lt;img src=x onerror=alert(1)&gt;")
                .doesNotContain("<script>unsafe</script>", "<img src=x onerror=alert(1)>");
        snapshot("support-client-thread", page.getContentAsString());
        mvc.perform(get(path).cookie(otherCookie)).andExpect(status().isNotFound());
        mvc.perform(formPost("/app/support", otherCookie).with(request -> {request.setRequestURI(path + "/messages"); return request;})
                .param("body", "Attempt to access another client thread")).andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path + "/messages")
                .cookie(ownerCookie).param("body", "Without CSRF")).andExpect(status().isForbidden());
        String adminPath = "/admin/support/" + id;
        mvc.perform(formPost(adminPath, adminCookie).with(request -> {request.setRequestURI(adminPath + "/messages"); return request;})
                .param("body", "Мы проверили ситуацию. Уточните, пожалуйста, номер счёта."))
                .andExpect(redirectedUrl(adminPath));
        assertThat(support.thread(owner, false, id, UUID.randomUUID()).ticket().status().name()).isEqualTo("WAITING_CUSTOMER");
        String adminThread = mvc.perform(get(adminPath).cookie(adminCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        snapshot("support-admin-thread", adminThread);
        long version = support.thread(operator, true, id, UUID.randomUUID()).ticket().version();
        mvc.perform(formPost(adminPath, adminCookie).with(request -> {request.setRequestURI(adminPath + "/status"); return request;})
                .param("version", Long.toString(version)).param("status", "RESOLVED")).andExpect(redirectedUrl(adminPath));
        mvc.perform(formPost(adminPath, adminCookie).with(request -> {request.setRequestURI(adminPath + "/status"); return request;})
                .param("version", Long.toString(version)).param("status", "OPEN")).andExpect(status().isConflict());
        mvc.perform(formPost(path, ownerCookie).with(request -> {request.setRequestURI(path + "/messages"); return request;})
                .param("body", "Нужна дополнительная помощь, вопрос ещё актуален.")).andExpect(redirectedUrl(path));
        assertThat(support.thread(owner, false, id, UUID.randomUUID()).ticket().status().name()).isEqualTo("OPEN");
        assertThat(support.thread(owner, false, id, UUID.randomUUID()).messages()).hasSize(3);
        String ownerList = mvc.perform(get("/app/support").cookie(ownerCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        snapshot("support-client-list", ownerList);
        String adminList = mvc.perform(get("/admin/support").cookie(adminCookie)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        snapshot("support-admin-list", adminList);
        assertThat(support.list(other, false, "", 0).items()).isEmpty();
        assertThat(db.queryForObject("SELECT count(*) FROM audit_events WHERE target_id=? AND action='SUPPORT_STATUS_CHANGED'", Long.class, id)).isEqualTo(1);
        try (var connection = runtime(); var statement = connection.createStatement()) {
            for (String sql : new String[] {"UPDATE support_messages SET body='changed'", "DELETE FROM support_messages",
                    "UPDATE support_tickets SET owner_id='" + other + "' WHERE id='" + id + "'"}) {
                assertThatExceptionOfType(SQLException.class).isThrownBy(() -> statement.execute(sql))
                        .satisfies(ex -> assertThat(ex.getSQLState()).isEqualTo("42501"));
            }
        }
    }

    @Test @Order(26)
    void supportValidatesInputLimitsSpamAndPaginatesWithoutExposingOtherClients() throws Exception {
        var account = createAccount("support-limits");
        UUID owner = db.queryForObject("SELECT id FROM users WHERE email_normalized=?", UUID.class, account[0]);
        var cookie = sessionCookie(authenticatedSession(owner).getId());
        for (String invalid : new String[] {"", "short", "x".repeat(4001), "bad\u0000message", "😀".repeat(5)}) {
            mvc.perform(formPost("/app/support/new", cookie).with(request -> {request.setRequestURI("/app/support"); return request;})
                    .param("subject", "Valid subject").param("category", "QUESTION").param("body", invalid))
                    .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("role=\"alert\"")));
        }
        assertThat(db.queryForObject("SELECT count(*) FROM support_tickets WHERE owner_id=?", Long.class, owner)).isZero();
        mvc.perform(formPost("/app/support/new", cookie).with(request -> {request.setRequestURI("/app/support"); return request;})
                .param("subject", "😀😀").param("category", "QUESTION").param("body", "Подробное описание вопроса"))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("role=\"alert\"")));
        UUID first = null;
        for (int index = 0; index < 5; index++) {
            UUID id = support.create(owner, "Обращение " + index, "QUESTION", "Подробное описание вопроса", UUID.randomUUID());
            if (first == null) first = id;
        }
        assertThatThrownBy(() -> support.create(owner, "Too many tickets", "QUESTION", "Detailed question", UUID.randomUUID()))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode().value()).isEqualTo(429));
        for (int index = 0; index < 17; index++) db.update("INSERT INTO support_tickets(id,owner_id,subject,category,status) VALUES (?,?,?,'OTHER','RESOLVED')",
                UUID.randomUUID(), owner, "Pagination fixture " + index);
        assertThat(support.list(owner, false, "", 0).items()).hasSize(20);
        assertThat(support.list(owner, false, "", 0).hasNext()).isTrue();
        assertThat(support.list(owner, false, "", 1).items()).hasSize(2);
        assertThat(support.list(owner, false, "", 1).hasNext()).isFalse();
        assertThat(support.list(owner, false, "OPEN", 0).items()).hasSize(5);
        for (String filter : new String[] {"INVALID", "' OR 1=1 --"}) {
            mvc.perform(get("/app/support").cookie(cookie).param("status", filter)).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/app/support").cookie(cookie).param("page", "-1")).andExpect(status().isBadRequest());
        for (int index = 0; index < 30; index++) support.reply(owner, false, first, "Дополнительная информация", UUID.randomUUID());
        UUID ticket = first;
        assertThatThrownBy(() -> support.reply(owner, false, ticket, "Too many replies", UUID.randomUUID()))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode().value()).isEqualTo(429));
    }

    private org.springframework.session.data.redis.RedisIndexedSessionRepository.RedisSession authenticatedSession(UUID user) {
        var session = sessions.createSession();
        session.setAttribute("userId", user.toString());
        session.setAttribute("securityVersion", identity.byId(user).version());
        session.setAttribute("createdAt", java.time.Instant.now().getEpochSecond());
        session.setAttribute("mfaComplete", true);
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, user.toString());
        sessions.save(session);
        return session;
    }

    private String[] createAccount(String suffix) {
        String email = suffix + "-" + UUID.randomUUID() + "@example.com";
        String password = "A long unique test phrase 428!";
        identity.requestRegistration(email, suffix, UUID.randomUUID());
        assertThat(identity.completeRegistration(tokenFrom(registrationJob(email)), "Тестовый пользователь", password,
                true, suffix + "-complete", UUID.randomUUID())).isTrue();
        return new String[] {email,password};
    }

    private static jakarta.servlet.http.Cookie sessionCookie(String id) {
        return new jakarta.servlet.http.Cookie("__Host-keirogrid-session", java.util.Base64.getEncoder()
                .encodeToString(id.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder formPost(String path, jakarta.servlet.http.Cookie... cookies) throws Exception {
        var initial=get(path).secure(true);
        if(cookies.length>0) initial.cookie(cookies);
        var response = mvc.perform(initial).andExpect(status().isOk()).andReturn().getResponse();
        var matcher = java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(response.getContentAsString());
        assertThat(matcher.find()).isTrue();
        var result=org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).secure(true)
                .cookie(response.getCookie("__Host-keirogrid-csrf")).param("_csrf", matcher.group(1));
        if(cookies.length>0) result.cookie(cookies);
        return result;
    }

    private java.util.Map<String,Object> registrationJob(String email) {
        return db.queryForMap("SELECT j.* FROM mail_jobs j JOIN auth_tokens t ON j.token_id=t.id JOIN registration_requests r ON t.registration_id=r.id WHERE r.email_normalized=? ORDER BY t.generation DESC LIMIT 1", email);
    }

    private String tokenFrom(java.util.Map<String,Object> job) {
        var payload = new com.keirogrid.platform.security.EncryptedPayload((String) job.get("key_id"),
                (byte[]) job.get("nonce"), (byte[]) job.get("encrypted_payload"));
        return new String(secrets.cipher().decrypt("MAIL_JOB", (UUID) job.get("id"), payload),
                java.nio.charset.StandardCharsets.UTF_8).split("token=", 2)[1];
    }

    @Test @Order(98)
    void postgresOutageReturns503WithoutConfirmingRegistrationAndRecovers() throws Exception {
        String email="database-outage-"+UUID.randomUUID()+"@example.invalid";
        var registration=formPost("/auth/register").param("email",email);
        var docker=org.testcontainers.DockerClientFactory.instance().client();
        try {
            setPausedWithTransportRetry(POSTGRES.getContainerId(),true);
            mvc.perform(registration).andExpect(status().isServiceUnavailable())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("Сервис временно недоступен")))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(email))))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SQLException"))));
        } finally {
            setPausedWithTransportRetry(POSTGRES.getContainerId(),false);
        }
        assertThat(db.queryForObject("SELECT count(*) FROM registration_requests WHERE email_normalized=?",Long.class,email)).isZero();
        mvc.perform(get("/auth/register")).andExpect(status().isOk());
    }

    private static void setPausedWithTransportRetry(String id,boolean paused) throws InterruptedException {
        var docker=org.testcontainers.DockerClientFactory.instance().client();
        for(int attempt=0;attempt<3;attempt++) {
            try {
                if(Boolean.TRUE.equals(docker.inspectContainerCmd(id).exec().getState().getPaused())==paused)return;
                if(paused)docker.pauseContainerCmd(id).exec();else docker.unpauseContainerCmd(id).exec();
                assertThat(Boolean.TRUE.equals(docker.inspectContainerCmd(id).exec().getState().getPaused())).isEqualTo(paused);
                return;
            } catch(RuntimeException ex) {
                boolean transport=false;
                for(Throwable cause=ex;cause!=null;cause=cause.getCause())if(cause instanceof java.io.IOException)transport=true;
                if(!transport || attempt==2)throw ex;
                Thread.sleep(150);
            }
        }
    }

    @Test
    @Order(99)
    void redisOutageDoesNotFallBackToLocalSessionsAndReadinessFails() throws Exception {
        var session = sessions.createSession();
        session.setAttribute("userId", UUID.randomUUID().toString());
        sessions.save(session);
        int webPort = environment.getRequiredProperty("local.server.port", Integer.class);
        int managementPort = environment.getRequiredProperty("local.management.port", Integer.class);
        String cookieValue = java.util.Base64.getEncoder().encodeToString(session.getId().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        REDIS.stop();
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            var privateRequest = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + webPort + "/app"))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .header("Cookie", "__Host-keirogrid-session=" + cookieValue).GET().build();
            assertThat(client.send(privateRequest, java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(503);
            assertThat(request(client, webPort, "/").statusCode()).isEqualTo(200);
            var publicRequest = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + webPort + "/faq"))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .header("Cookie", "__Host-keirogrid-session=" + cookieValue).GET().build();
            var publicResponse = client.send(publicRequest, java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(publicResponse.statusCode()).isEqualTo(200);
            assertThat(publicResponse.headers().allValues("Set-Cookie"))
                    .noneMatch(value -> value.startsWith("__Host-keirogrid-session="));
            assertThat(request(client, managementPort, "/actuator/health/readiness").statusCode()).isEqualTo(503);
        }
    }

    private static java.net.http.HttpResponse<String> request(java.net.http.HttpClient client, int port, String path)
            throws java.io.IOException, InterruptedException {
        return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + path))
                .timeout(java.time.Duration.ofSeconds(10)).GET().build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }
}
