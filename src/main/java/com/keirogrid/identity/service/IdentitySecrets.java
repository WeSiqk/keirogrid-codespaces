package com.keirogrid.identity.service;

import com.keirogrid.platform.security.PayloadCipher;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Properties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public final class IdentitySecrets {
    private final PayloadCipher cipher;
    private final byte[] rateKey;

    public IdentitySecrets(Environment environment) {
        try {
            var properties = new Properties();
            try (var input = Files.newInputStream(Path.of(environment.getProperty(
                    "keirogrid.identity.secrets-file", "/run/secrets/IDENTITY_KEYS")))) {
                properties.load(input);
            }
            String active = properties.getProperty("active");
            var keys = new HashMap<String, byte[]>();
            for (String id : properties.stringPropertyNames()) {
                if (!id.equals("active") && !id.equals("rate")) keys.put(id, decode(properties.getProperty(id)));
            }
            cipher = new PayloadCipher(active, keys);
            rateKey = decode(properties.getProperty("rate"));
        } catch (Exception ex) {
            throw new IllegalStateException("Identity key ring is missing or invalid");
        }
    }

    private static byte[] decode(String value) {
        if (value == null || !value.matches("[a-fA-F0-9]{64}") || value.matches("0{64}")) {
            throw new IllegalArgumentException("Invalid identity key");
        }
        return HexFormat.of().parseHex(value);
    }

    public PayloadCipher cipher() { return cipher; }
    public byte[] rateKey() { return rateKey.clone(); }
    @Override public String toString() { return "IdentitySecrets[redacted]"; }
}
