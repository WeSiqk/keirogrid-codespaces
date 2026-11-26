package com.keirogrid.identity.domain;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Passwords retain their exact Unicode sequence; only blocklist lookup folds case. */
public final class PasswordPolicy {
    private final Set<String> blocked;

    public PasswordPolicy() {
        var resource = PasswordPolicy.class.getResourceAsStream("/security/common-passwords.txt");
        if (resource == null) {
            throw new IllegalStateException("Password blocklist is unavailable");
        }
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.UTF_8))) {
            blocked = reader.lines().filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> line.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
        } catch (IOException ex) {
            throw new IllegalStateException("Password blocklist is unavailable");
        }
        if (blocked.isEmpty()) {
            throw new IllegalStateException("Password blocklist is empty");
        }
    }

    public Result check(String password) {
        if (password == null || password.length() > 256) {
            return Result.LENGTH;
        }
        for (int index = 0; index < password.length(); index++) {
            char unit = password.charAt(index);
            if (Character.isHighSurrogate(unit)) {
                if (index + 1 == password.length() || !Character.isLowSurrogate(password.charAt(++index))) {
                    return Result.INVALID_UNICODE;
                }
            } else if (Character.isLowSurrogate(unit)) {
                return Result.INVALID_UNICODE;
            }
        }
        int length = password.codePointCount(0, password.length());
        if (length < 15 || length > 128) {
            return Result.LENGTH;
        }
        return blocked.contains(password.toLowerCase(Locale.ROOT)) ? Result.COMMON : Result.ACCEPTED;
    }

    public enum Result { ACCEPTED, LENGTH, COMMON, INVALID_UNICODE }
}
