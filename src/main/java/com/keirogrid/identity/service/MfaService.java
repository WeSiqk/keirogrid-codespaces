package com.keirogrid.identity.service;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import com.keirogrid.identity.domain.ActionToken;
import com.keirogrid.notification.MailQueue;
import com.keirogrid.platform.security.EncryptedPayload;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class MfaService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DefaultRedisScript<Long> CREATE = new DefaultRedisScript<>("""
            redis.call('HSET',KEYS[1],'uid',ARGV[1],'version',ARGV[2],'enroll',ARGV[3],'attempts','0')
            redis.call('EXPIRE',KEYS[1],300)
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> ATTEMPT = new DefaultRedisScript<>("""
            if redis.call('EXISTS',KEYS[1])==0 then return 0 end
            local count=redis.call('HINCRBY',KEYS[1],'attempts',1)
            if count>5 then redis.call('DEL',KEYS[1]); return 0 end
            return count
            """, Long.class);
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IdentityService identity;
    private final IdentityRateLimiter limits;
    private final PasswordWork passwords;
    private final IdentitySecrets secrets;
    private final MailQueue mail;
    private final StringRedisTemplate redis;
    private final String namespace;
    private final TimeBasedOneTimePasswordGenerator totp = new TimeBasedOneTimePasswordGenerator();

    public MfaService(JdbcTemplate db, PlatformTransactionManager manager, IdentityService identity,
            IdentityRateLimiter limits, PasswordWork passwords, IdentitySecrets secrets, MailQueue mail,
            StringRedisTemplate redis, Environment environment) {
        this.db=db; tx=new TransactionTemplate(manager); this.identity=identity; this.limits=limits;
        this.passwords=passwords; this.secrets=secrets; this.mail=mail; this.redis=redis;
        namespace="kg:" + environment.getProperty("spring.profiles.active","local") + ":mfa:";
    }

    public String challenge(IdentityService.User user) {
        String id=UUID.randomUUID().toString();
        redis.execute(CREATE,List.of(namespace+id),user.id().toString(),Long.toString(user.version()),user.mfa()?"0":"1");
        return id;
    }

    public Challenge pending(String id) {
        if (id==null || !id.matches("[a-f0-9-]{36}")) return null;
        Map<Object,Object> values=redis.opsForHash().entries(namespace+id);
        if (values.isEmpty()) return null;
        try {
            var user=identity.byId(UUID.fromString((String)values.get("uid")));
            long version=Long.parseLong((String)values.get("version"));
            boolean enroll="1".equals(values.get("enroll"));
            if (user==null || !user.status().equals("ACTIVE") || user.version()!=version
                    || (enroll && (!user.role().equals("ADMIN") || user.mfa())) || (!enroll && !user.mfa())) {
                clear(id); return null;
            }
            return new Challenge(id,user,enroll);
        } catch (IllegalArgumentException ex) { clear(id); return null; }
    }

    public IdentityService.User completeLogin(String id,String code,String ip,UUID requestId) {
        var challenge=pending(id);
        if (challenge==null || challenge.enroll || !limits.mfa(challenge.user.id(),ip)) return null;
        Long attempt=redis.execute(ATTEMPT,List.of(namespace+id));
        if (attempt==null || attempt==0) return null;
        var user=tx.execute(status -> {
            var current=lockedUser(challenge.user.id(),challenge.user.version());
            if (current==null || !current.mfa() || !factor(current.id(),code)) return null;
            audit(current.id(),"MFA_LOGIN_SUCCEEDED",requestId);
            return current;
        });
        if (user!=null && Boolean.TRUE.equals(redis.delete(namespace+id))) return user;
        if (attempt>=5) clear(id);
        return null;
    }

    public Setup beginSetup(IdentityService.User user,String password,String ip,UUID requestId) {
        if (!limits.mfa(user.id(),ip) || !passwords.matches(password,user.passwordHash())) return null;
        return createSetup(user,requestId);
    }

    public Setup beginAdminSetup(String challengeId,String ip,UUID requestId) {
        var challenge=pending(challengeId);
        if (challenge==null || !challenge.enroll || !limits.mfa(challenge.user.id(),ip)) return null;
        return createSetup(challenge.user,requestId);
    }

    private Setup createSetup(IdentityService.User user,UUID requestId) {
        byte[] raw=new byte[20]; RANDOM.nextBytes(raw);
        var token=ActionToken.generate();
        var encrypted=secrets.cipher().encrypt("MFA_SECRET",user.id(),raw);
        return tx.execute(status -> {
            writeLock();
            var current=lockedUser(user.id(),user.version());
            if (current==null || current.mfa()) return null;
            int saved=db.update("""
                    INSERT INTO mfa_credentials(user_id,encrypted_secret,nonce,key_id,setup_token_hash,setup_expires_at)
                    VALUES (?,?,?,?,?,now()+interval '5 minutes')
                    ON CONFLICT(user_id) DO UPDATE SET encrypted_secret=excluded.encrypted_secret,nonce=excluded.nonce,
                      key_id=excluded.key_id,setup_token_hash=excluded.setup_token_hash,setup_expires_at=excluded.setup_expires_at,
                      setup_attempts=0,last_accepted_step=-1,version=mfa_credentials.version+1
                    WHERE mfa_credentials.enabled_at IS NULL
                    """,user.id(),encrypted.ciphertext(),encrypted.nonce(),encrypted.keyId(),token.digest());
            if (saved!=1) return null;
            audit(user.id(),"MFA_SETUP_STARTED",requestId);
            return new Setup(org.bouncycastle.util.encoders.Base32.toBase32String(raw).replace("=",""),token.value());
        });
    }

    public List<String> confirmSetup(IdentityService.User user,String setupToken,String code,String ip,UUID requestId) {
        if (!limits.mfa(user.id(),ip)) return null;
        String digest;
        try { digest=ActionToken.parse(setupToken).digest(); } catch (IllegalArgumentException ex) { return null; }
        return tx.execute(status -> {
            writeLock();
            var current=lockedUser(user.id(),user.version());
            if (current==null || current.mfa()) return null;
            var rows=db.queryForList("SELECT * FROM mfa_credentials WHERE user_id=? AND enabled_at IS NULL AND setup_token_hash=? AND setup_expires_at>now() AND setup_attempts<5 FOR UPDATE",user.id(),digest);
            if (rows.isEmpty()) return null;
            db.update("UPDATE mfa_credentials SET setup_attempts=setup_attempts+1 WHERE user_id=?",user.id());
            var row=rows.getFirst();
            long step=matchingStep(user.id(),row,code);
            if (step<0) return null;
            capacity();
            db.update("UPDATE mfa_credentials SET enabled_at=now(),last_accepted_step=?,setup_token_hash=NULL,setup_expires_at=NULL,version=version+1 WHERE user_id=?",step,user.id());
            db.update("UPDATE users SET mfa_enabled=true,security_version=security_version+1,updated_at=now() WHERE id=?",user.id());
            List<String> codes=replaceCodes(user.id());
            mail.enqueue("MFA_CHANGED",current.email(),"",null,user.id(),Instant.now().plusSeconds(86400));
            audit(user.id(),"MFA_ENABLED",requestId);
            return codes;
        });
    }

    public Setup setupView(IdentityService.User user,String rawToken) {
        String digest;
        try { digest=ActionToken.parse(rawToken).digest(); } catch (IllegalArgumentException ex) { return null; }
        var rows=db.queryForList("SELECT * FROM mfa_credentials WHERE user_id=? AND enabled_at IS NULL AND setup_token_hash=? AND setup_expires_at>now() AND setup_attempts<5",user.id(),digest);
        if (rows.isEmpty()) return null;
        var row=rows.getFirst();
        byte[] raw=secrets.cipher().decrypt("MFA_SECRET",user.id(),new EncryptedPayload((String)row.get("key_id"),(byte[])row.get("nonce"),(byte[])row.get("encrypted_secret")));
        return new Setup(org.bouncycastle.util.encoders.Base32.toBase32String(raw).replace("=",""),rawToken);
    }

    public List<String> regenerate(IdentityService.User user,String password,String code,String ip,UUID requestId) {
        if (!limits.mfa(user.id(),ip) || !passwords.matches(password,user.passwordHash())) return null;
        return tx.execute(status -> {
            writeLock();
            var current=lockedUser(user.id(),user.version());
            if (current==null || !current.mfa() || !factor(user.id(),code)) return null;
            capacity();
            List<String> codes=replaceCodes(user.id());
            db.update("UPDATE users SET security_version=security_version+1,updated_at=now() WHERE id=?",user.id());
            mail.enqueue("MFA_CHANGED",current.email(),"",null,user.id(),Instant.now().plusSeconds(86400));
            audit(user.id(),"MFA_RECOVERY_REGENERATED",requestId);
            return codes;
        });
    }

    public boolean disable(IdentityService.User user,String password,String code,String ip,UUID requestId) {
        if (user.role().equals("ADMIN") || !limits.mfa(user.id(),ip) || !passwords.matches(password,user.passwordHash())) return false;
        return Boolean.TRUE.equals(tx.execute(status -> {
            writeLock();
            var current=lockedUser(user.id(),user.version());
            if (current==null || !current.mfa() || !factor(user.id(),code)) return false;
            capacity();
            db.update("DELETE FROM mfa_recovery_codes WHERE user_id=?",user.id());
            db.update("DELETE FROM mfa_credentials WHERE user_id=?",user.id());
            db.update("UPDATE users SET mfa_enabled=false,security_version=security_version+1,updated_at=now() WHERE id=?",user.id());
            mail.enqueue("MFA_CHANGED",current.email(),"",null,user.id(),Instant.now().plusSeconds(86400));
            audit(user.id(),"MFA_DISABLED",requestId);
            return true;
        }));
    }

    public boolean reauthenticate(IdentityService.User user,String password,String code,String ip) {
        if (!limits.login(com.keirogrid.identity.domain.EmailAddress.parse(user.email()).key(),ip)
                || (user.mfa() && !limits.mfa(user.id(),ip)) || !passwords.matches(password,user.passwordHash())) return false;
        return Boolean.TRUE.equals(tx.execute(status -> {
            var current=lockedUser(user.id(),user.version());
            return current!=null && (!current.mfa() || factor(current.id(),code));
        }));
    }

    private boolean factor(UUID user,String code) {
        if (code==null || code.length()>64) return false;
        var rows=db.queryForList("SELECT * FROM mfa_credentials WHERE user_id=? AND enabled_at IS NOT NULL FOR UPDATE",user);
        if (rows.isEmpty()) return false;
        var row=rows.getFirst();
        if (code.matches("[0-9]{6}")) {
            long step=matchingStep(user,row,code);
            return step>=0 && db.update("UPDATE mfa_credentials SET last_accepted_step=?,version=version+1 WHERE user_id=? AND last_accepted_step<?",step,user,step)==1;
        }
        String normalized=code.replace("-","").toLowerCase(java.util.Locale.ROOT);
        if (!normalized.matches("[a-f0-9]{32}")) return false;
        return db.update("UPDATE mfa_recovery_codes SET used_at=now() WHERE user_id=? AND code_digest=? AND used_at IS NULL",user,recoveryDigest(user,normalized))==1;
    }

    private long matchingStep(UUID user,Map<String,Object> row,String code) {
        if (code==null || !code.matches("[0-9]{6}")) return -1;
        byte[] raw=secrets.cipher().decrypt("MFA_SECRET",user,new EncryptedPayload((String)row.get("key_id"),(byte[])row.get("nonce"),(byte[])row.get("encrypted_secret")));
        var key=new SecretKeySpec(raw,totp.getAlgorithm());
        long now=Instant.now().getEpochSecond()/30;
        long last=((Number)row.get("last_accepted_step")).longValue();
        try {
            for (long step=now+1;step>=now-1;step--) {
                if (step>last && totp.validateOneTimePassword(key,Instant.ofEpochSecond(step*30),code)) return step;
            }
        } catch (java.security.InvalidKeyException ex) { throw new IllegalStateException("MFA key is invalid"); }
        return -1;
    }

    private List<String> replaceCodes(UUID user) {
        db.update("DELETE FROM mfa_recovery_codes WHERE user_id=?",user);
        var result=new ArrayList<String>();
        for (int index=0;index<10;index++) {
            byte[] raw=new byte[16]; RANDOM.nextBytes(raw);
            String code=HexFormat.of().formatHex(raw);
            db.update("INSERT INTO mfa_recovery_codes(id,user_id,code_digest) VALUES (?,?,?)",UUID.randomUUID(),user,recoveryDigest(user,code));
            result.add(code.substring(0,8)+"-"+code.substring(8,16)+"-"+code.substring(16,24)+"-"+code.substring(24));
        }
        return List.copyOf(result);
    }

    private static String recoveryDigest(UUID user,String code) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(("mfa-recovery:"+user+":"+code).getBytes(StandardCharsets.US_ASCII))); }
        catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException("Recovery verification unavailable"); }
    }

    private IdentityService.User lockedUser(UUID user,long version) {
        if (db.query("SELECT id FROM users WHERE id=? FOR UPDATE",(row,index)->row.getObject(1),user).isEmpty()) return null;
        var current=identity.byId(user);
        return current.status().equals("ACTIVE") && current.version()==version ? current : null;
    }
    private void writeLock() { db.queryForObject("SELECT pg_advisory_xact_lock(741231,1)",Object.class); }
    private void capacity() { if (!mail.hasCapacity()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE); }
    public void clear(String id) { if (id!=null && id.matches("[a-f0-9-]{36}")) redis.delete(namespace+id); }
    private void audit(UUID user,String action,UUID requestId) {
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,'MFA',?,'SUCCESS',?)",UUID.randomUUID(),user,action,user,requestId);
    }
    public record Setup(String secret,String token) { @Override public String toString() { return "MfaSetup[redacted]"; } }
    public record Challenge(String id,IdentityService.User user,boolean enroll) { @Override public String toString() { return "MfaChallenge[redacted]"; } }
}
