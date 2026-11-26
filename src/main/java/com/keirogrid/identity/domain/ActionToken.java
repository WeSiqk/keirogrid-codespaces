package com.keirogrid.identity.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/** Raw value belongs only in the email payload and final POST; persistence uses digest(). */
public final class ActionToken {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final String value;

    private ActionToken(String value) { this.value = value; }

    public static ActionToken generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return new ActionToken(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
    }

    public static ActionToken parse(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Invalid action token");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(value);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(value)) {
            throw new IllegalArgumentException("Invalid action token");
        }
        return new ActionToken(value);
    }

    public String value() { return value; }

    public String digest() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Required SHA-256 provider unavailable");
        }
    }

    @Override
    public String toString() { return "ActionToken[redacted]"; }
}
