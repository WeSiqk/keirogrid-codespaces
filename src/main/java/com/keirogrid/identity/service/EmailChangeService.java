package com.keirogrid.identity.service;

import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.identity.domain.EmailAddress;
import com.keirogrid.notification.MailQueue;
import com.keirogrid.platform.configuration.SiteProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EmailChangeService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final MfaService mfa;
    private final IdentityRateLimiter limits;
    private final MailQueue mail;
    private final String origin;
    public EmailChangeService(JdbcTemplate db,PlatformTransactionManager manager,MfaService mfa,
            IdentityRateLimiter limits,MailQueue mail,SiteProperties site) {
        this.db=db;tx=new TransactionTemplate(manager);this.mfa=mfa;this.limits=limits;this.mail=mail;
        origin=site.publicBaseUrl().toString().replaceAll("/$","");
    }

    public boolean request(IdentityService.User user,String input,String password,String code,String ip,UUID requestId) {
        var email=EmailAddress.parse(input);
        if (!mfa.reauthenticate(user,password,code,ip)) return false;
        if (email.key().equals(EmailAddress.parse(user.email()).key())) return true;
        if (!limits.mail("email-change",email.key(),ip)) return true;
        return Boolean.TRUE.equals(tx.execute(status -> {
            lock();
            var available=db.queryForObject("SELECT NOT EXISTS(SELECT 1 FROM users WHERE email_normalized=?)",Boolean.class,email.key());
            if (!Boolean.TRUE.equals(available)) return true;
            if (!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE id=? AND security_version=? AND status='ACTIVE')",Boolean.class,user.id(),user.version()))) return false;
            capacity();
            db.update("UPDATE email_change_requests SET status='SUPERSEDED',version=version+1 WHERE user_id=? AND status='PENDING'",user.id());
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND purpose IN ('EMAIL_OLD','EMAIL_NEW') AND consumed_at IS NULL",user.id());
            UUID id=UUID.randomUUID();
            Instant expiry=Instant.now().plusSeconds(1800);
            db.update("INSERT INTO email_change_requests(id,user_id,old_email,new_email,new_email_normalized,security_version,expires_at) VALUES (?,?,?,?,?,?,?)",
                    id,user.id(),user.email(),email.display(),email.key(),user.version(),java.sql.Timestamp.from(expiry));
            issue(id,user,"EMAIL_OLD",user.email(),expiry);
            issue(id,user,"EMAIL_NEW",email.display(),expiry);
            audit(user.id(),"EMAIL_CHANGE_REQUESTED",id,requestId);
            return true;
        }));
    }

    private void issue(UUID change,IdentityService.User user,String purpose,String recipient,Instant expiry) {
        UUID tokenId=UUID.randomUUID();
        var token=ActionToken.generate();
        db.update("INSERT INTO auth_tokens(id,user_id,email_change_request_id,purpose,token_hash,generation,expires_at) VALUES (?,?,?,?,?,?,?)",
                tokenId,user.id(),change,purpose,token.digest(),user.version(),java.sql.Timestamp.from(expiry));
        String path=purpose.equals("EMAIL_OLD")?"/auth/email/confirm-old":"/auth/email/confirm-new";
        mail.enqueue(purpose,recipient,origin+path+"?token="+token.value(),tokenId,user.id(),expiry);
    }

    public String target(String raw,String purpose,String ip) {
        limited(ip);
        var token=lookup(raw,purpose);
        return token==null ? null : token.newEmail;
    }

    public Confirmation confirm(String raw,String purpose,String ip,UUID requestId) {
        limited(ip);
        try {
            return tx.execute(status -> {
                lock();
                var token=lookup(raw,purpose);
                if (token==null) return null;
                db.update("UPDATE auth_tokens SET consumed_at=now() WHERE id=?",token.id);
                if (purpose.equals("EMAIL_OLD")) db.update("UPDATE email_change_requests SET old_confirmed_at=now(),version=version+1 WHERE id=?",token.change);
                else db.update("UPDATE email_change_requests SET new_confirmed_at=now(),version=version+1 WHERE id=?",token.change);
                boolean both=Boolean.TRUE.equals(db.queryForObject("SELECT old_confirmed_at IS NOT NULL AND new_confirmed_at IS NOT NULL FROM email_change_requests WHERE id=?",Boolean.class,token.change));
                if (!both) { audit(token.user,"EMAIL_CHANGE_SIDE_CONFIRMED",token.change,requestId);return new Confirmation(token.user,false); }
                capacity();
                int updated=db.update("UPDATE users SET email_original=?,email_normalized=?,security_version=security_version+1,updated_at=now() WHERE id=? AND security_version=? AND status='ACTIVE'",
                        token.newEmail,token.normalized,token.user,token.generation);
                if (updated!=1) throw new IllegalStateException("Email change became stale");
                db.update("UPDATE email_change_requests SET status='COMPLETED',version=version+1 WHERE id=?",token.change);
                db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND consumed_at IS NULL",token.user);
                mail.enqueue("EMAIL_CHANGED",token.oldEmail,"",null,token.user,Instant.now().plusSeconds(86400));
                mail.enqueue("EMAIL_CHANGED",token.newEmail,"",null,token.user,Instant.now().plusSeconds(86400));
                audit(token.user,"EMAIL_CHANGE_COMPLETED",token.change,requestId);
                return new Confirmation(token.user,true);
            });
        } catch (org.springframework.dao.DataIntegrityViolationException ex) { return null; }
    }

    private Token lookup(String raw,String purpose) {
        if (!purpose.equals("EMAIL_OLD") && !purpose.equals("EMAIL_NEW")) return null;
        String digest;
        try { digest=ActionToken.parse(raw).digest(); } catch (IllegalArgumentException ex) { return null; }
        var found=db.query("""
                SELECT t.id,t.user_id,t.generation,e.id AS change_id,e.old_email,e.new_email,e.new_email_normalized
                FROM auth_tokens t JOIN email_change_requests e ON e.id=t.email_change_request_id JOIN users u ON u.id=t.user_id
                WHERE t.token_hash=? AND t.purpose=? AND t.consumed_at IS NULL AND t.expires_at>now()
                  AND e.status='PENDING' AND e.expires_at>now() AND e.security_version=t.generation
                  AND u.status='ACTIVE' AND u.security_version=t.generation
                """,(row,index)->new Token(row.getObject("id",UUID.class),row.getObject("user_id",UUID.class),row.getObject("change_id",UUID.class),
                        row.getLong("generation"),row.getString("old_email"),row.getString("new_email"),row.getString("new_email_normalized")),digest,purpose);
        return found.isEmpty()?null:found.getFirst();
    }
    private void limited(String ip) {
        if (!limits.token(ip)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS);
    }
    private void capacity() {
        if (!mail.hasCapacity(2)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE);
    }
    private void lock() { db.queryForObject("SELECT pg_advisory_xact_lock(741231,1)",Object.class); }
    private void audit(UUID user,String action,UUID target,UUID requestId) {
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,'EMAIL_CHANGE',?,'SUCCESS',?)",UUID.randomUUID(),user,action,target,requestId);
    }
    private record Token(UUID id,UUID user,UUID change,long generation,String oldEmail,String newEmail,String normalized) { @Override public String toString(){return "EmailChangeToken[redacted]";} }
    public record Confirmation(UUID user,boolean completed) {}
}
