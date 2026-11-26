package com.keirogrid.invoice;

import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.identity.service.IdentityRateLimiter;
import com.keirogrid.identity.service.IdentitySecrets;
import com.keirogrid.platform.configuration.SiteProperties;
import com.keirogrid.platform.security.EncryptedPayload;
import com.keirogrid.platform.web.RequestLimitExceeded;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** PostgreSQL is the authority for all DEMO transitions and resumable jobs. */
@Service
public class DemoProcessingAdapter implements ProcessingGateway,DemoSimulationPort {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IdentitySecrets secrets;
    private final IdentityRateLimiter limits;
    private final Clock clock;
    private final String origin;
    public DemoProcessingAdapter(JdbcTemplate db,PlatformTransactionManager manager,IdentitySecrets secrets,
            IdentityRateLimiter limits,Clock clock,SiteProperties site) {
        this.db=db;tx=new TransactionTemplate(manager);this.secrets=secrets;this.limits=limits;this.clock=clock;
        origin=site.publicBaseUrl().toString().replaceAll("/$","");
    }

    @Override public Capabilities getCapabilities(){return new Capabilities("DEMO","DEMO_USDT",true);}

    @Override public Invoice createInvoice(CreateCommand command,String key) {
        var c=normalize(command);
        if(key==null || !key.matches("[A-Za-z0-9._-]{16,128}")) throw new IllegalArgumentException("Invalid submission key");
        String hash=fingerprint(c);
        return tx.execute(transaction->{
            requireMerchant(c.merchantId(),c.actor(),true);
            var cached=db.queryForList("SELECT request_hash,resource_id FROM idempotency_records WHERE merchant_id=? AND operation='CREATE_INVOICE' AND key=? AND expires_at>?",
                    c.merchantId(),key,time(clock.instant()));
            if(!cached.isEmpty()) {
                if(!hash.equals(cached.getFirst().get("request_hash"))) throw conflict();
                return getInvoice((UUID)cached.getFirst().get("resource_id"),c.merchantId());
            }
            var store=db.queryForList("SELECT status FROM stores WHERE id=? AND merchant_id=? FOR UPDATE",c.storeId(),c.merchantId());
            if(store.isEmpty()) throw missing();
            if(!"ACTIVE".equals(store.getFirst().get("status"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            if(db.queryForObject("SELECT count(*) FROM invoices WHERE store_id=? AND external_order_id=? AND mode='DEMO'",Long.class,c.storeId(),c.orderId())>0) throw conflict();
            Instant now=clock.instant();
            Instant day=now.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
            if(db.queryForObject("SELECT count(*) FROM invoices WHERE merchant_id=? AND created_at>=?",Long.class,c.merchantId(),time(day))>=1000) throw new RequestLimitExceeded(86400);
            if(!limits.invoiceCreation(c.merchantId())) throw new RequestLimitExceeded(60);
            UUID id=UUID.randomUUID();
            ActionToken token=ActionToken.generate();
            var encrypted=secrets.cipher().encrypt("INVOICE_TOKEN",id,token.value().getBytes(StandardCharsets.US_ASCII));
            db.update("""
                    INSERT INTO invoices(id,merchant_id,store_id,external_order_id,title,description,amount,expires_at,
                    public_token_hash,encrypted_public_token,token_nonce,token_key_id,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """,id,c.merchantId(),c.storeId(),c.orderId(),c.title(),c.description(),c.amount(),time(now.plusSeconds(c.expiresInSeconds())),
                    token.digest(),encrypted.ciphertext(),encrypted.nonce(),encrypted.keyId(),time(now),time(now));
            event(id,c.merchantId(),c.actor(),"CREATED",null,"OPEN",1,now,c.requestId());
            db.update("DELETE FROM idempotency_records WHERE merchant_id=? AND operation='CREATE_INVOICE' AND key=?",c.merchantId(),key);
            db.update("INSERT INTO idempotency_records(id,merchant_id,operation,key,request_hash,resource_id,expires_at,created_at) VALUES (?,?,'CREATE_INVOICE',?,?,?,?,?)",
                    UUID.randomUUID(),c.merchantId(),key,hash,id,time(now.plusSeconds(86400)),time(now));
            return getInvoice(id,c.merchantId());
        });
    }

    @Override public Invoice getInvoice(UUID id,UUID merchant) {
        var rows=db.query("SELECT i.*,s.name AS store_name FROM invoices i JOIN stores s ON s.id=i.store_id AND s.merchant_id=i.merchant_id WHERE i.id=? AND i.merchant_id=?",this::invoiceRow,id,merchant);
        if(rows.isEmpty()) throw missing();
        return rows.getFirst();
    }

    @Override public Invoice cancelInvoice(UUID id,UUID merchant,UUID actor,long version,UUID requestId) {
        return tx.execute(transaction->{
            requireMerchant(merchant,actor,false);
            State state=locked(id,merchant);
            state=expire(state);
            if(state.status.equals("CANCELLED")) return getInvoice(id,merchant);
            if(!state.status.equals("OPEN") || state.version!=version) throw conflict();
            transition(state,"CANCELLED","CANCELLED",actor,requestId);
            return getInvoice(id,merchant);
        });
    }

    @Override public Invoice simulate(UUID id,UUID merchant,UUID actor,String outcome,long version,UUID requestId) {
        if(!List.of("PAID","FAILED").contains(outcome)) throw new IllegalArgumentException("Invalid DEMO scenario");
        return tx.execute(transaction->{
            requireMerchant(merchant,actor,false);
            State state=expire(locked(id,merchant));
            var existing=db.queryForList("SELECT scenario FROM demo_jobs WHERE invoice_id=?",id);
            if(!existing.isEmpty() && outcome.equals(existing.getFirst().get("scenario"))) return getInvoice(id,merchant);
            if(!state.status.equals("OPEN") || state.version!=version || !existing.isEmpty()) throw conflict();
            transition(state,"PENDING","DETECTED",actor,requestId);
            db.update("INSERT INTO demo_jobs(id,invoice_id,scenario,due_at) VALUES (?,?,?,?)",UUID.randomUUID(),id,outcome,time(clock.instant().plusSeconds(5)));
            return getInvoice(id,merchant);
        });
    }

    /** One bounded batch, callable by a scheduler or an operator test after a restart. */
    public int processDue() {
        return tx.execute(transaction->{
            Instant now=clock.instant();
            var expired=db.query("SELECT * FROM invoices WHERE status='OPEN' AND expires_at<=? ORDER BY expires_at,id LIMIT 25 FOR UPDATE SKIP LOCKED",this::stateRow,time(now));
            expired.forEach(this::expire);
            var jobs=db.queryForList("SELECT * FROM demo_jobs WHERE (status='READY' AND due_at<=?) OR (status='CLAIMED' AND lease_until<=?) ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED",time(now),time(now));
            if(jobs.isEmpty()) return expired.size();
            var job=jobs.getFirst(); UUID jobId=(UUID)job.get("id");
            db.update("UPDATE demo_jobs SET status='CLAIMED',lease_owner=?,lease_until=?,attempts=attempts+1 WHERE id=?",UUID.randomUUID(),time(now.plusSeconds(30)),jobId);
            var states=db.query("SELECT * FROM invoices WHERE id=? FOR UPDATE",this::stateRow,job.get("invoice_id"));
            State state=states.getFirst();
            if(state.status.equals("PENDING")) {
                String target=(String)job.get("scenario");
                transition(state,target,target.equals("PAID")?"PAYMENT_CONFIRMED":"PAYMENT_FAILED",null,UUID.randomUUID());
            }
            db.update("UPDATE demo_jobs SET status='COMPLETED',lease_owner=NULL,lease_until=NULL,last_error_code=NULL WHERE id=?",jobId);
            return expired.size()+1;
        });
    }

    private void requireMerchant(UUID merchant,UUID actor,boolean lock) {
        var rows=db.queryForList("SELECT status FROM merchants WHERE id=? AND owner_user_id=?"+(lock?" FOR UPDATE":""),merchant,actor);
        if(rows.isEmpty()) throw missing();
        if(!"ACTIVE".equals(rows.getFirst().get("status"))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    private State locked(UUID id,UUID merchant) {
        var rows=db.query("SELECT * FROM invoices WHERE id=? AND merchant_id=? FOR UPDATE",this::stateRow,id,merchant);
        if(rows.isEmpty()) throw missing();return rows.getFirst();
    }
    private State expire(State state) {
        if(state.status.equals("OPEN") && !state.expires.isAfter(clock.instant())) return transition(state,"EXPIRED","EXPIRED",null,UUID.randomUUID());
        return state;
    }
    private State transition(State state,String status,String event,UUID actor,UUID requestId) {
        Instant now=clock.instant();
        int count=db.update("UPDATE invoices SET status=?,version=version+1,updated_at=? WHERE id=? AND merchant_id=? AND version=? AND status=?",
                status,time(now),state.id,state.merchant,state.version,state.status);
        if(count!=1) throw conflict();
        event(state.id,state.merchant,actor,event,state.status,status,state.version+1,now,requestId);
        return new State(state.id,state.merchant,status,state.version+1,state.expires);
    }
    private void event(UUID id,UUID merchant,UUID actor,String type,String old,String status,long version,Instant now,UUID requestId) {
        db.update("INSERT INTO invoice_events(id,invoice_id,merchant_id,event_id,event_type,old_status,new_status,actor_id,occurred_at,version_after) VALUES (?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(),id,merchant,UUID.randomUUID(),type,old,status,actor,time(now),version);
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,merchant_id,action,target_type,target_id,result,request_id) VALUES (?,?,?,?,?,'INVOICE',?,'SUCCESS',?)",
                UUID.randomUUID(),time(now),actor,merchant,"DEMO_"+type,id,requestId);
    }
    private Invoice invoiceRow(ResultSet row,int index) throws SQLException {
        UUID id=row.getObject("id",UUID.class),merchant=row.getObject("merchant_id",UUID.class);
        String token=new String(secrets.cipher().decrypt("INVOICE_TOKEN",id,new EncryptedPayload(row.getString("token_key_id"),row.getBytes("token_nonce"),row.getBytes("encrypted_public_token"))),StandardCharsets.US_ASCII);
        var events=db.query("SELECT * FROM invoice_events WHERE invoice_id=? AND merchant_id=? ORDER BY version_after",(r,n)->new Event(r.getString("event_type"),r.getString("old_status"),r.getString("new_status"),r.getObject("occurred_at",OffsetDateTime.class).toInstant()),id,merchant);
        return new Invoice(id,row.getObject("store_id",UUID.class),row.getString("store_name"),row.getString("external_order_id"),row.getString("title"),row.getString("description"),row.getBigDecimal("amount"),row.getString("status"),row.getObject("created_at",OffsetDateTime.class).toInstant(),row.getObject("expires_at",OffsetDateTime.class).toInstant(),row.getLong("version"),origin+"/pay/"+token,events);
    }
    private State stateRow(ResultSet row,int index) throws SQLException {return new State(row.getObject("id",UUID.class),row.getObject("merchant_id",UUID.class),row.getString("status"),row.getLong("version"),row.getObject("expires_at",OffsetDateTime.class).toInstant());}
    private record State(UUID id,UUID merchant,String status,long version,Instant expires) {}
    private static OffsetDateTime time(Instant instant){return instant.atOffset(ZoneOffset.UTC);}
    static ResponseStatusException missing(){return new ResponseStatusException(HttpStatus.NOT_FOUND);}
    static ResponseStatusException conflict(){return new ResponseStatusException(HttpStatus.CONFLICT);}
    private static CreateCommand normalize(CreateCommand c) {
        if(c==null || c.merchantId()==null || c.storeId()==null || c.actor()==null || c.requestId()==null || c.amount()==null
                || c.amount().scale()>6 || c.amount().signum()<=0 || c.amount().compareTo(new BigDecimal("1000000"))>0 || c.expiresInSeconds()<300 || c.expiresInSeconds()>86400) throw new IllegalArgumentException("Invalid invoice");
        return new CreateCommand(c.merchantId(),c.storeId(),c.actor(),text(c.orderId(),1,100),text(c.title(),1,120),text(c.description(),0,1000),c.amount().setScale(6),c.expiresInSeconds(),c.requestId());
    }
    private static String text(String value,int min,int max) {
        if(value==null || value.length()>max || value.strip().length()<min || value.codePoints().anyMatch(ch->Character.isISOControl(ch)&&ch!='\n'&&ch!='\r'&&ch!='\t')) throw new IllegalArgumentException("Invalid invoice field");
        return value.strip().replace("\r\n","\n").replace('\r','\n');
    }
    private static String fingerprint(CreateCommand c) {
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            for(String value:List.of(c.storeId().toString(),c.orderId(),c.title(),c.description(),c.amount().toPlainString(),"DEMO_USDT",Integer.toString(c.expiresInSeconds()))) {
                byte[] bytes=value.getBytes(StandardCharsets.UTF_8);
                hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch(java.security.GeneralSecurityException ex){throw new IllegalStateException("SHA-256 unavailable");}
    }
}
