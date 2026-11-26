package com.keirogrid.identity.service;

import com.keirogrid.notification.MailQueue;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AccountSecurityService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final PasswordWork passwords;
    private final MfaService mfa;
    private final MailQueue mail;
    public AccountSecurityService(JdbcTemplate db,PlatformTransactionManager manager,PasswordWork passwords,MfaService mfa,MailQueue mail){this.db=db;tx=new TransactionTemplate(manager);this.passwords=passwords;this.mfa=mfa;this.mail=mail;}
    public List<Event> events(UUID user,int page) {
        if(page<0||page>10000)throw new IllegalArgumentException("Invalid page");
        return db.query("""
                SELECT occurred_at,action,result FROM audit_events WHERE (actor_id=? OR target_id=?)
                AND action IN ('REGISTRATION_COMPLETED','PASSWORD_AUTHENTICATED','PASSWORD_AUTHENTICATION_FAILED',
                  'LOGIN_SUCCEEDED','PASSWORD_RESET_COMPLETED','PASSWORD_CHANGED','MFA_SETUP_STARTED','MFA_ENABLED',
                  'MFA_DISABLED','MFA_RECOVERY_REGENERATED','MFA_LOGIN_SUCCEEDED','EMAIL_CHANGE_REQUESTED','EMAIL_CHANGED',
                  'USER_BLOCKED','USER_RESTORED','SESSION_REVOKED','OTHER_SESSIONS_REVOKED')
                ORDER BY occurred_at DESC,id LIMIT 20 OFFSET ?
                """,(r,n)->new Event(r.getObject("occurred_at",OffsetDateTime.class),r.getString("action"),r.getString("result")),user,user,page*20);
    }
    public boolean changePassword(IdentityService.User user,String current,String code,String replacement,String confirmation,String ip,UUID requestId) {
        if(replacement==null || !replacement.equals(confirmation) || replacement.equals(current) || !passwords.acceptable(replacement))return false;
        if(!mfa.reauthenticate(user,current,code,ip))return false;
        String encoded=passwords.encode(replacement);
        return Boolean.TRUE.equals(tx.execute(transaction->{
            db.queryForObject("SELECT pg_advisory_xact_lock(741231,1)",Object.class);
            if(!mail.hasCapacity())throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            if(db.update("UPDATE users SET password_hash=?,security_version=security_version+1,updated_at=now() WHERE id=? AND security_version=? AND status='ACTIVE'",encoded,user.id(),user.version())!=1)return false;
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND consumed_at IS NULL",user.id());
            mail.enqueue("PASSWORD_CHANGED",user.email(),"",null,user.id(),Instant.now().plusSeconds(86400));
            db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,'PASSWORD_CHANGED','IDENTITY',?,'SUCCESS',?)",UUID.randomUUID(),user.id(),user.id(),requestId);
            return true;
        }));
    }
    public record Event(OffsetDateTime occurredAt,String action,String result) {}
}
