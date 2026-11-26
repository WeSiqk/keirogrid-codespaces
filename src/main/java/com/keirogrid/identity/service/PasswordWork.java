package com.keirogrid.identity.service;

import com.keirogrid.identity.domain.PasswordPolicy;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class PasswordWork {
    private final PasswordEncoder encoder;
    private final Semaphore slots = new Semaphore(2);
    private final PasswordPolicy policy = new PasswordPolicy();
    private final String dummy;

    public PasswordWork(PasswordEncoder encoder) {
        this.encoder = encoder;
        dummy = encoder.encode(java.util.UUID.randomUUID().toString());
    }

    public boolean acceptable(String value) { return policy.check(value) == PasswordPolicy.Result.ACCEPTED; }

    public String encode(String value) {
        if (!acceptable(value)) throw new IllegalArgumentException("Password does not meet policy");
        acquire();
        try { return encoder.encode(value); } finally { slots.release(); }
    }

    public boolean matches(String value, String encoded) {
        if (value == null || value.length() > 256) return false;
        acquire();
        try { return encoder.matches(value, encoded == null ? dummy : encoded) && encoded != null; }
        finally { slots.release(); }
    }

    public boolean needsUpgrade(String encoded) { return encoder.upgradeEncoding(encoded); }
    public String upgradeVerified(String value) {
        acquire();
        try { return encoder.encode(value); } finally { slots.release(); }
    }

    private void acquire() {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
