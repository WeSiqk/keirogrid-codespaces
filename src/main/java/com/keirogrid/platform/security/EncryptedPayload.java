package com.keirogrid.platform.security;

/** Immutable storage envelope. Ciphertext includes the GCM authentication tag. */
public record EncryptedPayload(String keyId, byte[] nonce, byte[] ciphertext) {
    public EncryptedPayload {
        if (keyId == null || !keyId.matches("[A-Za-z0-9_-]{1,48}") || nonce == null || nonce.length != 12
                || ciphertext == null || ciphertext.length < 16 || ciphertext.length > 65552) {
            throw new IllegalArgumentException("Invalid encrypted payload");
        }
        nonce = nonce.clone();
        ciphertext = ciphertext.clone();
    }

    @Override public byte[] nonce() { return nonce.clone(); }
    @Override public byte[] ciphertext() { return ciphertext.clone(); }
    @Override public String toString() { return "EncryptedPayload[redacted]"; }
}
