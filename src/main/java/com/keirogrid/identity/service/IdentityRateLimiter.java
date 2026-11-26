package com.keirogrid.identity.service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class IdentityRateLimiter {
    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
            for i,key in ipairs(KEYS) do
              local count=tonumber(redis.call('GET',key) or '0')
              if count>=tonumber(ARGV[(i-1)*2+1]) then return 0 end
            end
            for i,key in ipairs(KEYS) do
              local count=redis.call('INCR',key)
              if count==1 then redis.call('EXPIRE',key,ARGV[(i-1)*2+2]) end
            end
            return 1
            """, Long.class);
    private final StringRedisTemplate redis;
    private final byte[] key;
    private final String namespace;
    private final int registrationEmail, resetEmail, mailIp, cooldown, loginEmail, loginIp, tokenIp;

    public IdentityRateLimiter(StringRedisTemplate redis, IdentitySecrets secrets, Environment environment) {
        this.redis = redis;
        key = secrets.rateKey();
        namespace = "kg:" + environment.getProperty("spring.profiles.active", "local") + ":rate:";
        registrationEmail = setting(environment, "registration-email-hour", 5);
        resetEmail = setting(environment, "reset-email-hour", 3);
        mailIp = setting(environment, "mail-ip-hour", 30);
        cooldown = setting(environment, "resend-seconds", 60);
        loginEmail = setting(environment, "login-account-quarter-hour", 10);
        loginIp = setting(environment, "login-ip-quarter-hour", 60);
        tokenIp = setting(environment, "token-ip-quarter-hour", 30);
    }

    public boolean mail(String operation, String email, String ip) {
        int emailLimit = operation.equals("registration") ? registrationEmail : resetEmail;
        return allow(operation, List.of(new Limit("ip:" + ip, mailIp, 3600),
                new Limit("email:" + email, emailLimit, 3600), new Limit("cooldown:" + email, 1, cooldown)));
    }

    // Count all attempts: this is stricter than the minimum failed-attempt limit and bounds Argon2 work.
    public boolean login(String email, String ip) {
        return allow("login", List.of(new Limit("ip:" + ip, loginIp, 900), new Limit("email:" + email, loginEmail, 900)));
    }

    public boolean token(String ip) {
        return allow("token", List.of(new Limit("ip:" + ip, tokenIp, 900)));
    }

    public boolean mfa(java.util.UUID user, String ip) {
        return allow("mfa", List.of(new Limit("account:" + user, 10, 900), new Limit("ip:" + ip, 60, 900)));
    }
    public boolean invoiceCreation(java.util.UUID merchant) {
        String day=java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        return allow("invoice-create",List.of(new Limit("minute:"+merchant,30,60),new Limit("day:"+day+":"+merchant,1000,86400)));
    }
    public boolean checkout(String tokenDigest,String ip) {
        return allow("checkout",List.of(new Limit("token-ip:"+tokenDigest+":"+ip,30,60),new Limit("ip:"+ip,300,60)));
    }

    public boolean support(java.util.UUID user, boolean newTicket) {
        return newTicket
                ? allow("support-create", List.of(new Limit("account:" + user, 5, 3600)))
                : allow("support-reply", List.of(new Limit("account:" + user, 30, 3600)));
    }

    private boolean allow(String operation, List<Limit> limits) {
        var keys = new ArrayList<String>();
        var arguments = new ArrayList<String>();
        for (var limit : limits) {
            keys.add(namespace + operation + ":" + digest(limit.identifier));
            arguments.add(Integer.toString(limit.maximum));
            arguments.add(Integer.toString(limit.seconds));
        }
        return Long.valueOf(1).equals(redis.execute(LIMIT, keys, arguments.toArray()));
    }

    private String digest(String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException("Rate limiter unavailable");
        }
    }

    private record Limit(String identifier, int maximum, int seconds) {}

    private static int setting(Environment environment, String name, int fallback) {
        int value = environment.getProperty("keirogrid.limits." + name, Integer.class, fallback);
        if (value < 1 || value > 100000) throw new IllegalArgumentException("Invalid identity rate limit");
        return value;
    }
}
