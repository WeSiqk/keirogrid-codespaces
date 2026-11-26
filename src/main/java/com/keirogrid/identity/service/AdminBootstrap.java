package com.keirogrid.identity.service;

import com.keirogrid.identity.domain.EmailAddress;
import com.keirogrid.identity.domain.PasswordPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Explicit operator process; no default account and no startup-time role promotion. */
public final class AdminBootstrap {
    private AdminBootstrap() {}

    public static void main(String[] args) {
        try {
            String email=required("BOOTSTRAP_ADMIN_EMAIL");
            String password=readSecret(required("BOOTSTRAP_PASSWORD_FILE"));
            String dbPassword=readSecret(required("DB_PASSWORD_FILE"));
            try(var connection=DriverManager.getConnection(required("DB_URL"),"keirogrid_runtime",dbPassword)) {
                boolean created=bootstrap(connection,email,password,"Администратор");
                System.out.println(created ? "Administrator created. MFA enrollment is required before access."
                        : "An administrator already exists. No accounts were changed.");
            }
        } catch (Exception ex) { throw new IllegalStateException("Administrator bootstrap failed; verify operator inputs and database availability"); }
    }

    public static boolean bootstrap(Connection connection,String rawEmail,String password,String displayName) throws SQLException {
        var email=EmailAddress.parse(rawEmail);
        if (new PasswordPolicy().check(password)!=PasswordPolicy.Result.ACCEPTED || displayName==null
                || displayName.strip().length()<2 || displayName.length()>100 || displayName.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid bootstrap input");
        }
        boolean autoCommit=connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            connection.setSchema("keirogrid");
            try(var lock=connection.createStatement()) { lock.execute("SELECT pg_advisory_xact_lock(741231,1)"); }
            try(var check=connection.createStatement();var rows=check.executeQuery("SELECT EXISTS(SELECT 1 FROM users WHERE global_role='ADMIN')")) {
                rows.next(); if(rows.getBoolean(1)) { connection.rollback(); return false; }
            }
            try(var check=connection.prepareStatement("SELECT EXISTS(SELECT 1 FROM users WHERE email_normalized=?)")) {
                check.setString(1,email.key());
                try(var rows=check.executeQuery()) {
                    rows.next(); if(rows.getBoolean(1)) throw new IllegalStateException("Existing accounts cannot be promoted by bootstrap");
                }
            }
            UUID user=UUID.randomUUID();
            String hash=new Argon2PasswordEncoder(16,32,1,19456,2).encode(password);
            try(var insert=connection.prepareStatement("INSERT INTO users(id,email_original,email_normalized,password_hash,display_name,global_role,email_verified_at) VALUES (?,?,?,?,?,'ADMIN',now())")) {
                insert.setObject(1,user);insert.setString(2,email.display());insert.setString(3,email.key());
                insert.setString(4,hash);insert.setString(5,displayName.strip());insert.executeUpdate();
            }
            try(var insert=connection.prepareStatement("INSERT INTO merchants(id,owner_user_id,display_name,contact_email) VALUES (?,?,?,?)")) {
                insert.setObject(1,UUID.randomUUID());insert.setObject(2,user);insert.setString(3,displayName.strip());insert.setString(4,email.display());insert.executeUpdate();
            }
            try(var audit=connection.prepareStatement("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,'ADMIN_BOOTSTRAPPED','IDENTITY',?,'SUCCESS',?)")) {
                audit.setObject(1,UUID.randomUUID());audit.setObject(2,user);audit.setObject(3,user);audit.setObject(4,UUID.randomUUID());audit.executeUpdate();
            }
            connection.commit();return true;
        } catch (SQLException | RuntimeException ex) { connection.rollback();throw ex; }
        finally { connection.setAutoCommit(autoCommit); }
    }

    private static String required(String key) {
        String value=System.getenv(key);
        if(value==null || value.isBlank()) throw new IllegalArgumentException("Missing operator configuration");
        return value;
    }
    private static String readSecret(String filename) throws java.io.IOException {
        Path path=Path.of(filename);
        if(Files.size(path)>1024) throw new IllegalArgumentException("Invalid secret file size");
        String value=Files.readString(path,StandardCharsets.UTF_8);
        if(value.endsWith("\r\n")) return value.substring(0,value.length()-2);
        return value.endsWith("\n") ? value.substring(0,value.length()-1) : value;
    }
}
