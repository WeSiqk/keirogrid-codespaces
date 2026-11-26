package com.keirogrid.platform.persistence;

import org.flywaydb.core.Flyway;

/** Separate operator process: the web application never receives DDL credentials. */
public final class DatabaseMigrator {
    private DatabaseMigrator() {}

    public static void main(String[] args) throws java.io.IOException {
        String password = java.nio.file.Files.readString(java.nio.file.Path.of(
                required("MIGRATOR_PASSWORD_FILE"))).strip();
        Flyway.configure()
                .dataSource(required("DB_URL"), "keirogrid_migrator", password)
                .defaultSchema("keirogrid")
                .schemas("keirogrid")
                .createSchemas(false)
                .cleanDisabled(true)
                .validateMigrationNaming(true)
                .load()
                .migrate();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing migration setting: " + name);
        }
        return value;
    }
}
