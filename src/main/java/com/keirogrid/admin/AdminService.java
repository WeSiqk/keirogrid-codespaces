package com.keirogrid.admin;

import com.keirogrid.identity.service.IdentityService;
import com.keirogrid.identity.service.IdentitySessionService;
import com.keirogrid.identity.service.MfaService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IdentityService identity;
    private final IdentitySessionService sessions;
    private final MfaService mfa;
    private final Clock clock;
    public AdminService(JdbcTemplate db,PlatformTransactionManager manager,IdentityService identity,IdentitySessionService sessions,MfaService mfa,Clock clock){this.db=db;tx=new TransactionTemplate(manager);this.identity=identity;this.sessions=sessions;this.mfa=mfa;this.clock=clock;}
    private IdentityService.User admin(UUID actor) {
        var user=identity.byId(actor);
        if(user==null || !user.role().equals("ADMIN") || !user.status().equals("ACTIVE") || !user.mfa()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return user;
    }
    public Overview overview(UUID actor) {
        admin(actor);
        return new Overview(count("SELECT count(*) FROM users"),count("SELECT count(*) FROM stores"),count("SELECT count(*) FROM invoices"),
                count("SELECT count(*) FROM mail_jobs WHERE status='FAILED'"),count("SELECT count(*) FROM mail_jobs WHERE status IN ('READY','CLAIMED')"),count("SELECT count(*) FROM demo_jobs WHERE status IN ('READY','CLAIMED','FAILED')"),
                count("SELECT count(*) FROM support_tickets WHERE status<>'RESOLVED'"));
    }
    private long count(String sql){return db.queryForObject(sql,Long.class);}
    public List<StoreView> stores(UUID actor,int page,UUID requestId) {
        admin(actor);page(page);audit(actor,null,"ADMIN_STORES_VIEWED",requestId);
        return db.query("SELECT id,name,status,created_at FROM stores ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",(r,n)->new StoreView(r.getObject("id",UUID.class),r.getString("name"),r.getString("status"),r.getObject("created_at",OffsetDateTime.class)),page*20);
    }
    public List<UserView> users(UUID actor,String query,int page) {
        admin(actor);page(page);if(query.length()>254 || query.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid search");
        return db.query("SELECT id,email_original,display_name,global_role,status,mfa_enabled,security_version,created_at FROM users WHERE position(lower(?) in email_normalized)>0 OR position(lower(?) in lower(display_name))>0 ORDER BY created_at DESC,id LIMIT 20 OFFSET ?",this::userRow,query.strip(),query.strip(),page*20);
    }
    public UserDetails details(UUID actor,UUID target,UUID requestId) {
        admin(actor);
        var users=db.query("SELECT id,email_original,display_name,global_role,status,mfa_enabled,security_version,created_at FROM users WHERE id=?",this::userRow,target);
        if(users.isEmpty()) throw missing();
        audit(actor,target,"ADMIN_USER_VIEWED",requestId);
        var stores=db.query("SELECT s.id,s.name,s.status,s.created_at FROM stores s JOIN merchants m ON m.id=s.merchant_id WHERE m.owner_user_id=? ORDER BY s.created_at DESC,s.id LIMIT 5",(r,n)->new StoreView(r.getObject("id",UUID.class),r.getString("name"),r.getString("status"),r.getObject("created_at",OffsetDateTime.class)),target);
        var actions=db.query("SELECT action,reason,created_at FROM admin_actions WHERE target_id=? ORDER BY created_at DESC,id LIMIT 20",(r,n)->new ActionView(r.getString("action"),r.getString("reason"),r.getObject("created_at",OffsetDateTime.class)),target);
        return new UserDetails(users.getFirst(),stores,actions);
    }
    public void status(UUID actor,UUID target,String desired,long version,String reason,String password,String code,String ip,UUID requestId) {
        if(!List.of("ACTIVE","BLOCKED").contains(desired)) throw new IllegalArgumentException("Invalid user status");
        reason(reason);reauthenticate(actor,password,code,ip);
        tx.executeWithoutResult(transaction->{
            db.queryForObject("SELECT pg_advisory_xact_lock(741231,1)",Object.class);
            admin(actor);
            var rows=db.query("SELECT id,email_original,display_name,global_role,status,mfa_enabled,security_version,created_at FROM users WHERE id=? FOR UPDATE",this::userRow,target);
            if(rows.isEmpty()) throw missing();var user=rows.getFirst();
            if(target.equals(actor) || user.status.equals("CLOSED")) throw forbidden();
            if(desired.equals("BLOCKED") && user.role.equals("ADMIN") && user.status.equals("ACTIVE") && count("SELECT count(*) FROM users WHERE global_role='ADMIN' AND status='ACTIVE'")<=1) throw forbidden();
            if(user.version!=version || user.status.equals(desired)) throw new ResponseStatusException(HttpStatus.CONFLICT);
            if(db.update("UPDATE users SET status=?,security_version=security_version+1,updated_at=now() WHERE id=? AND security_version=?",desired,target,version)!=1) throw new ResponseStatusException(HttpStatus.CONFLICT);
            db.update("UPDATE auth_tokens SET consumed_at=now() WHERE user_id=? AND consumed_at IS NULL",target);
            action(actor,target,desired.equals("BLOCKED")?"USER_BLOCKED":"USER_RESTORED",reason,requestId);
        });
        // security_version invalidates even a session missed by this best-effort physical cleanup.
        sessions.revokeAll(target);
    }
    public List<AuditView> audit(UUID actor,int page) {
        admin(actor);page(page);
        return db.query("SELECT occurred_at,actor_id,action,target_type,target_id,result,reason_code,request_id FROM audit_events ORDER BY occurred_at DESC,id LIMIT 50 OFFSET ?",(r,n)->new AuditView(r.getObject("occurred_at",OffsetDateTime.class),r.getObject("actor_id",UUID.class),r.getString("action"),r.getString("target_type"),r.getObject("target_id",UUID.class),r.getString("result"),r.getString("reason_code"),r.getObject("request_id",UUID.class)),page*50);
    }
    public List<JobView> jobs(UUID actor) {
        admin(actor);
        return db.query("SELECT id,'MAIL' AS kind,status,attempts,due_at,last_error_code FROM mail_jobs WHERE status IN ('READY','CLAIMED','FAILED') UNION ALL SELECT id,'DEMO' AS kind,status,attempts,due_at,last_error_code FROM demo_jobs WHERE status IN ('READY','CLAIMED','FAILED') ORDER BY due_at,id LIMIT 100",(r,n)->new JobView(r.getObject("id",UUID.class),r.getString("kind"),r.getString("status"),r.getInt("attempts"),r.getObject("due_at",OffsetDateTime.class),r.getString("last_error_code")));
    }
    public void retryDemo(UUID actor,UUID job,String reason,String password,String code,String ip,UUID requestId) {
        reason(reason);reauthenticate(actor,password,code,ip);
        tx.executeWithoutResult(transaction->{
            admin(actor);
            var rows=db.queryForList("SELECT j.status,j.lease_until,i.status AS invoice_status FROM demo_jobs j JOIN invoices i ON i.id=j.invoice_id WHERE j.id=? FOR UPDATE OF j",job);
            if(rows.isEmpty()) throw missing();var row=rows.getFirst();
            var now=clock.instant();
            boolean expired="CLAIMED".equals(row.get("status"))&&row.get("lease_until") instanceof java.sql.Timestamp lease&&!lease.toInstant().isAfter(now);
            if(!"PENDING".equals(row.get("invoice_status")) || (!"FAILED".equals(row.get("status"))&&!expired)) throw new ResponseStatusException(HttpStatus.CONFLICT);
            db.update("UPDATE demo_jobs SET status='READY',due_at=?,lease_owner=NULL,lease_until=NULL,last_error_code=NULL WHERE id=?",now.atOffset(ZoneOffset.UTC),job);
            action(actor,job,"DEMO_JOB_RETRIED",reason,requestId);
        });
    }
    private void reauthenticate(UUID actor,String password,String code,String ip){if(!mfa.reauthenticate(admin(actor),password,code,ip))throw forbidden();}
    private void action(UUID actor,UUID target,String action,String reason,UUID requestId) {
        db.update("INSERT INTO admin_actions(id,actor_id,target_id,action,reason,request_id) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),actor,target,action,reason.strip(),requestId);
        audit(actor,target,action,requestId);
    }
    private void audit(UUID actor,UUID target,String action,UUID requestId){db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,'ADMIN',?,'SUCCESS',?)",UUID.randomUUID(),actor,action,target,requestId);}
    private static void reason(String reason){if(reason==null||reason.strip().length()<3||reason.length()>500||reason.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Reason required");}
    private static void page(int page){if(page<0||page>10000)throw new IllegalArgumentException("Invalid page");}
    private static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND);}
    private static ResponseStatusException forbidden(){return new ResponseStatusException(HttpStatus.FORBIDDEN);}
    private UserView userRow(ResultSet r,int n) throws SQLException {return new UserView(r.getObject("id",UUID.class),r.getString("email_original"),r.getString("display_name"),r.getString("global_role"),r.getString("status"),r.getBoolean("mfa_enabled"),r.getLong("security_version"),r.getObject("created_at",OffsetDateTime.class));}
    public record Overview(long users,long stores,long invoices,long failedMail,long mailBacklog,long demoBacklog,long supportBacklog) {}
    public record UserView(UUID id,String email,String name,String role,String status,boolean mfa,long version,OffsetDateTime createdAt) {}
    public record StoreView(UUID id,String name,String status,OffsetDateTime createdAt) {}
    public record ActionView(String action,String reason,OffsetDateTime createdAt) {}
    public record UserDetails(UserView user,List<StoreView> stores,List<ActionView> actions) {}
    public record AuditView(OffsetDateTime occurredAt,UUID actor,String action,String targetType,UUID target,String result,String reason,UUID requestId) {}
    public record JobView(UUID id,String kind,String status,int attempts,OffsetDateTime dueAt,String error) {}
}
