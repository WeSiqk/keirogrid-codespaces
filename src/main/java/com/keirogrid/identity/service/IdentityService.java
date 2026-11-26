package com.keirogrid.identity.service;

import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.identity.domain.EmailAddress;
import com.keirogrid.notification.MailQueue;
import com.keirogrid.platform.configuration.SiteProperties;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityService {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final IdentityRateLimiter limits;
    private final PasswordWork passwords;
    private final MailQueue mail;
    private final String origin;

    public IdentityService(JdbcTemplate db, PlatformTransactionManager manager, IdentityRateLimiter limits,
            PasswordWork passwords, MailQueue mail, SiteProperties site) {
        this.db = db;
        transactions = new TransactionTemplate(manager);
        this.limits = limits;
        this.passwords = passwords;
        this.mail = mail;
        origin = site.publicBaseUrl().toString().replaceAll("/$", "");
    }

    public void requestRegistration(String input, String ip, UUID requestId) {
        var email = EmailAddress.parse(input);
        if (!limits.mail("registration", email.key(), ip)) return;
        transactions.executeWithoutResult(status -> {
            lock();
            if (byEmail(email.key()) != null || !mail.hasCapacity()) return;
            Long pending = db.queryForObject("SELECT count(*) FROM registration_requests WHERE completed_at IS NULL AND expires_at>now()", Long.class);
            if (pending >= 10000) return;
            var existing = db.queryForList("SELECT id,last_sent_at FROM registration_requests WHERE email_normalized=?", email.key());
            if (!existing.isEmpty() && ((java.sql.Timestamp) existing.getFirst().get("last_sent_at")).toInstant()
                    .plusSeconds(60).isAfter(Instant.now())) return;
            UUID registration = existing.isEmpty() ? UUID.randomUUID() : (UUID) existing.getFirst().get("id");
            db.update("""
                    INSERT INTO registration_requests(id,email_original,email_normalized,generation,last_sent_at,expires_at)
                    VALUES (?,?,?,1,now(),now()+interval '30 minutes')
                    ON CONFLICT(email_normalized) DO UPDATE SET email_original=excluded.email_original,
                      generation=registration_requests.generation+1,last_sent_at=now(),expires_at=excluded.expires_at,completed_at=NULL
                    """, registration, email.display(), email.key());
            Long generation = db.queryForObject("SELECT generation FROM registration_requests WHERE id=?", Long.class, registration);
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE registration_id=? AND consumed_at IS NULL", registration);
            issue("REGISTRATION", registration, null, generation, email.display(), 1800);
            audit(null, "REGISTRATION_REQUESTED", registration, requestId);
        });
    }

    public void requestReset(String input, String ip, UUID requestId) {
        var email = EmailAddress.parse(input);
        if (!limits.mail("reset", email.key(), ip)) return;
        transactions.executeWithoutResult(status -> {
            lock();
            User user = byEmail(email.key());
            if (user == null || !user.status.equals("ACTIVE") || !mail.hasCapacity()) return;
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND purpose='PASSWORD_RESET' AND consumed_at IS NULL", user.id);
            issue("PASSWORD_RESET", null, user.id, user.version, user.email, 900);
            audit(user.id, "PASSWORD_RESET_REQUESTED", user.id, requestId);
        });
    }

    private void issue(String purpose, UUID registration, UUID user, long generation, String email, int lifetime) {
        UUID id = UUID.randomUUID();
        var token = ActionToken.generate();
        Instant expires = Instant.now().plusSeconds(lifetime);
        db.update("INSERT INTO auth_tokens(id,user_id,registration_id,purpose,token_hash,generation,expires_at) VALUES (?,?,?,?,?,?,?)",
                id, user, registration, purpose, token.digest(), generation, java.sql.Timestamp.from(expires));
        String path = purpose.equals("REGISTRATION") ? "/auth/register/complete" : "/auth/reset/complete";
        mail.enqueue(purpose, email, origin + path + "?token=" + token.value(), id, user, expires);
    }

    public boolean validToken(String raw, String purpose, String ip) {
        if (!limits.token(ip)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
        try { return lookup(ActionToken.parse(raw).digest(), purpose) != null; }
        catch (IllegalArgumentException ex) { return false; }
    }

    public boolean completeRegistration(String raw, String name, String password, boolean terms, String ip, UUID requestId) {
        validateName(name);
        if (!terms || !validToken(raw, "REGISTRATION", ip) || !passwords.acceptable(password)) return false;
        String encoded = passwords.encode(password);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            lock();
            Token token = lookup(ActionToken.parse(raw).digest(), "REGISTRATION");
            if (token == null) return false;
            var pending = db.queryForMap("SELECT email_original,email_normalized FROM registration_requests WHERE id=?", token.registration);
            if (byEmail((String) pending.get("email_normalized")) != null) return false;
            UUID user = UUID.randomUUID();
            int created = db.update("""
                    INSERT INTO users(id,email_original,email_normalized,password_hash,display_name,email_verified_at)
                    VALUES (?,?,?,?,?,now()) ON CONFLICT(email_normalized) DO NOTHING
                    """, user, pending.get("email_original"), pending.get("email_normalized"), encoded, name.strip());
            if (created != 1) return false;
            db.update("INSERT INTO merchants(id,owner_user_id,display_name,contact_email) VALUES (?,?,?,?)",
                    UUID.randomUUID(), user, name.strip(), pending.get("email_original"));
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE id=?", token.id);
            db.update("UPDATE registration_requests SET completed_at=now() WHERE id=?", token.registration);
            audit(user, "REGISTRATION_COMPLETED", user, requestId);
            return true;
        }));
    }

    public UUID completeReset(String raw, String password, String ip, UUID requestId) {
        if (!validToken(raw, "PASSWORD_RESET", ip) || !passwords.acceptable(password)) return null;
        String encoded = passwords.encode(password);
        return transactions.execute(status -> {
            lock();
            Token token = lookup(ActionToken.parse(raw).digest(), "PASSWORD_RESET");
            if (token == null || !mail.hasCapacity()) return null;
            User user = byId(token.user);
            int updated = db.update("UPDATE users SET password_hash=?,security_version=security_version+1,updated_at=now() WHERE id=? AND security_version=? AND status='ACTIVE'", encoded, user.id, token.generation);
            if (updated != 1) return null;
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND consumed_at IS NULL", user.id);
            mail.enqueue("PASSWORD_CHANGED", user.email, "", null, user.id, Instant.now().plusSeconds(86400));
            audit(user.id, "PASSWORD_RESET_COMPLETED", user.id, requestId);
            return user.id;
        });
    }

    public User authenticatePassword(String input, String password, String ip, UUID requestId) {
        String email;
        try { email = EmailAddress.parse(input).key(); }
        catch (IllegalArgumentException ex) { email = "invalid-address"; }
        if (!limits.login(email, ip)) return null;
        User user = byEmail(email);
        boolean matched = passwords.matches(password, user == null ? null : user.passwordHash);
        if (!matched || user == null || !user.status.equals("ACTIVE")) {
            db.update("INSERT INTO audit_events(id,occurred_at,action,target_type,target_id,result,request_id) VALUES (?,now(),'PASSWORD_AUTHENTICATION_FAILED','IDENTITY',?,'DENIED',?)",
                    UUID.randomUUID(),user==null?null:user.id,requestId);
            return null;
        }
        if (passwords.needsUpgrade(user.passwordHash)) db.update("UPDATE users SET password_hash=?,updated_at=now() WHERE id=? AND password_hash=?",
                passwords.upgradeVerified(password),user.id,user.passwordHash);
        audit(user.id, "PASSWORD_AUTHENTICATED", user.id, requestId);
        return user;
    }

    public void recordLogin(UUID user,UUID requestId) { audit(user,"LOGIN_SUCCEEDED",user,requestId); }
    public void recordSessionRevocation(UUID user,boolean others,UUID requestId){audit(user,others?"OTHER_SESSIONS_REVOKED":"SESSION_REVOKED",user,requestId);}

    public User byId(UUID id) {
        var found = db.query("SELECT * FROM users WHERE id=?", this::mapUser, id);
        return found.isEmpty() ? null : found.getFirst();
    }

    private User byEmail(String email) {
        var found = db.query("SELECT * FROM users WHERE email_normalized=?", this::mapUser, email);
        return found.isEmpty() ? null : found.getFirst();
    }

    private Token lookup(String digest, String purpose) {
        var found = db.query("""
                SELECT t.* FROM auth_tokens t LEFT JOIN registration_requests r ON r.id=t.registration_id
                LEFT JOIN users u ON u.id=t.user_id WHERE t.token_hash=? AND t.purpose=?
                  AND t.consumed_at IS NULL AND t.expires_at>now()
                  AND ((t.purpose='REGISTRATION' AND r.completed_at IS NULL AND r.expires_at>now() AND r.generation=t.generation)
                    OR (t.purpose='PASSWORD_RESET' AND u.status='ACTIVE' AND u.security_version=t.generation))
                """, (row, index) -> new Token(row.getObject("id", UUID.class), row.getObject("registration_id", UUID.class),
                row.getObject("user_id", UUID.class), row.getLong("generation")), digest, purpose);
        return found.isEmpty() ? null : found.getFirst();
    }

    private void lock() { db.queryForObject("SELECT pg_advisory_xact_lock(741231,1)", Object.class); }

    private void audit(UUID actor, String action, UUID target, UUID requestId) {
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,'IDENTITY',?,'SUCCESS',?)",
                UUID.randomUUID(), actor, action, target, requestId);
    }

    private static void validateName(String value) {
        if (value == null || value.strip().codePointCount(0, value.strip().length()) < 2 || value.length() > 100
                || value.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid display name");
    }

    private User mapUser(ResultSet row, int index) throws SQLException {
        return new User(row.getObject("id", UUID.class), row.getString("email_original"), row.getString("display_name"),
                row.getString("password_hash"), row.getString("global_role"), row.getString("status"),
                row.getLong("security_version"), row.getBoolean("mfa_enabled"));
    }

    public record User(UUID id, String email, String name, String passwordHash, String role, String status, long version, boolean mfa) {
        @Override public String toString() { return "User[redacted]"; }
    }
    private record Token(UUID id, UUID registration, UUID user, long generation) {}
}
