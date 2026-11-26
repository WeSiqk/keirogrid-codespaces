package com.keirogrid.platform.persistence;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Fail startup against a fresh/unmigrated database, even before JPA entities exist. */
@Component
public class FoundationSchemaValidator implements ApplicationRunner {
    private final JdbcTemplate jdbc;

    public FoundationSchemaValidator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        String mode = jdbc.queryForObject(
                "SELECT value FROM keirogrid.platform_metadata WHERE name = 'processing_mode'", String.class);
        if (!"DEMO".equals(mode)) {
            throw new IllegalStateException("Database foundation is not configured for DEMO");
        }
    }
}
