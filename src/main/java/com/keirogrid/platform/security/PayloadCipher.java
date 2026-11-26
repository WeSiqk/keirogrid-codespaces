package com.keirogrid.platform.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** JCA AES-256-GCM with a fresh 96-bit nonce; AAD binds data to its purpose and row. */
public final class PayloadCipher {
    private final Map<String, SecretKey> keys;
    private final String activeKeyId;
    private final SecureRandom random = new SecureRandom();

    public PayloadCipher(String activeKeyId, Map<String, byte[]> keyMaterial) {
        if (keyMaterial == null || keyMaterial.isEmpty() || keyMaterial.size() > 8
                || activeKeyId == null || !keyMaterial.containsKey(activeKeyId)) {
            throw new IllegalArgumentException("Invalid encryption key ring");
        }
        var copy = new HashMap<String, SecretKey>();
        keyMaterial.forEach((id, bytes) -> {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,48}") || bytes == null || bytes.length != 32) {
                throw new IllegalArgumentException("Invalid encryption key ring");
            }
            copy.put(id, new SecretKeySpec(bytes, "AES"));
        });
        this.keys = Map.copyOf(copy);
        this.activeKeyId = activeKeyId;
    }

    public EncryptedPayload encrypt(String purpose, UUID rowId, byte[] plaintext) {
        if (plaintext == null || plaintext.length > 65536) {
            throw new IllegalArgumentException("Invalid payload size");
        }
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKeyId), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(activeKeyId, purpose, rowId));
            return new EncryptedPayload(activeKeyId, nonce, cipher.doFinal(plaintext));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Payload encryption failed");
        }
    }

    public byte[] decrypt(String purpose, UUID rowId, EncryptedPayload payload) {
        if (payload == null || !keys.containsKey(payload.keyId())) {
            throw new IllegalArgumentException("Payload cannot be decrypted");
        }
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keys.get(payload.keyId()), new GCMParameterSpec(128, payload.nonce()));
            cipher.updateAAD(aad(payload.keyId(), purpose, rowId));
            return cipher.doFinal(payload.ciphertext());
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Payload cannot be decrypted");
        }
    }

    private static byte[] aad(String keyId, String purpose, UUID rowId) {
        if (rowId == null || purpose == null || !purpose.matches("[A-Z_]{1,48}")) {
            throw new IllegalArgumentException("Invalid payload context");
        }
        return ("keirogrid:v1:" + keyId + ":" + purpose + ":" + rowId).getBytes(StandardCharsets.US_ASCII);
    }

    @Override public String toString() { return "PayloadCipher[redacted]"; }
}
