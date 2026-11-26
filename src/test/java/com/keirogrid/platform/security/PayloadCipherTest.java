package com.keirogrid.platform.security;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PayloadCipherTest {
    private static byte[] key() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    @Test
    void encryptsWithUniqueNoncesAndAuthenticatesPurposeAndRow() {
        var cipher = new PayloadCipher("mail-1", Map.of("mail-1", key()));
        var id = UUID.randomUUID();
        byte[] plaintext = "recipient and action link".getBytes(StandardCharsets.UTF_8);
        var first = cipher.encrypt("MAIL_JOB", id, plaintext);
        var second = cipher.encrypt("MAIL_JOB", id, plaintext);
        assertThat(first.nonce()).isNotEqualTo(second.nonce());
        assertThat(first.ciphertext()).isNotEqualTo(plaintext).isNotEqualTo(second.ciphertext());
        assertThat(cipher.decrypt("MAIL_JOB", id, first)).isEqualTo(plaintext);
        assertThatIllegalArgumentException().isThrownBy(() -> cipher.decrypt("TOTP_SECRET", id, first));
        assertThatIllegalArgumentException().isThrownBy(() -> cipher.decrypt("MAIL_JOB", UUID.randomUUID(), first));
    }

    @Test
    void rejectsTamperingAndWrongKeys() {
        var cipher = new PayloadCipher("mail-1", Map.of("mail-1", key()));
        var id = UUID.randomUUID();
        var payload = cipher.encrypt("MAIL_JOB", id, new byte[] {1, 2, 3});
        byte[] modified = payload.ciphertext();
        modified[0] ^= 1;
        var tampered = new EncryptedPayload(payload.keyId(), payload.nonce(), modified);
        assertThatIllegalArgumentException().isThrownBy(() -> cipher.decrypt("MAIL_JOB", id, tampered));
        var wrongKey = new PayloadCipher("mail-1", Map.of("mail-1", key()));
        assertThatIllegalArgumentException().isThrownBy(() -> wrongKey.decrypt("MAIL_JOB", id, payload));
    }

    @Test
    void rotatesWritesWhileRetainingOldKeyForPendingJobs() {
        byte[] oldKey = key();
        var id = UUID.randomUUID();
        var oldCipher = new PayloadCipher("old", Map.of("old", oldKey));
        var payload = oldCipher.encrypt("MAIL_JOB", id, new byte[] {42});
        var rotated = new PayloadCipher("new", Map.of("old", oldKey, "new", key()));
        assertThat(rotated.decrypt("MAIL_JOB", id, payload)).containsExactly((byte) 42);
        assertThat(rotated.encrypt("MAIL_JOB", id, new byte[] {42}).keyId()).isEqualTo("new");
        var removed = new PayloadCipher("new", Map.of("new", key()));
        assertThatIllegalArgumentException().isThrownBy(() -> removed.decrypt("MAIL_JOB", id, payload));
    }

    @Test
    void copiesSecretMaterialAndEnvelopesAndBoundsPayloadSize() {
        byte[] original = key();
        var cipher = new PayloadCipher("key", Map.of("key", original));
        var id = UUID.randomUUID();
        var payload = cipher.encrypt("MAIL_JOB", id, new byte[] {42});
        java.util.Arrays.fill(original, (byte) 0);
        payload.nonce()[0] ^= 1;
        payload.ciphertext()[0] ^= 1;
        assertThat(cipher.decrypt("MAIL_JOB", id, payload)).containsExactly((byte) 42);
        assertThat(cipher.toString()).isEqualTo("PayloadCipher[redacted]");
        assertThat(payload.toString()).isEqualTo("EncryptedPayload[redacted]");
        assertThatIllegalArgumentException().isThrownBy(() -> cipher.encrypt("MAIL_JOB", id, new byte[65537]));
        assertThatIllegalArgumentException().isThrownBy(() -> new PayloadCipher("key", Map.of("key", new byte[16])));
        assertThatIllegalArgumentException().isThrownBy(() -> new EncryptedPayload("key", new byte[11], new byte[16]));
    }
}
