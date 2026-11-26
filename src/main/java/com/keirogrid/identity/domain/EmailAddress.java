package com.keirogrid.identity.domain;

import java.net.IDN;
import java.util.Locale;
import java.util.regex.Pattern;

/** Product policy: ASCII dot-atom local part, IDNA domain, case-insensitive lookup. */
public final class EmailAddress {
    private static final Pattern LOCAL = Pattern.compile("[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*");
    private final String display;
    private final String key;

    private EmailAddress(String display, String key) {
        this.display = display;
        this.key = key;
    }

    public static EmailAddress parse(String input) {
        if (input == null || input.length() > 1024) {
            throw new IllegalArgumentException("Invalid email address");
        }
        String trimmed = input.strip();
        int at = trimmed.indexOf('@');
        if (at < 1 || at != trimmed.lastIndexOf('@')) {
            throw new IllegalArgumentException("Invalid email address");
        }
        String local = trimmed.substring(0, at);
        if (local.length() > 64 || !LOCAL.matcher(local).matches()) {
            throw new IllegalArgumentException("Invalid email address");
        }
        String domain;
        try {
            domain = IDN.toASCII(trimmed.substring(at + 1), IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid email address");
        }
        if (domain.isEmpty() || domain.length() > 253 || domain.startsWith(".") || domain.endsWith(".")
                || !domain.contains(".") || trimmed.length() > 254 || local.length() + 1 + domain.length() > 254) {
            throw new IllegalArgumentException("Invalid email address");
        }
        return new EmailAddress(local + "@" + domain, local.toLowerCase(Locale.ROOT) + "@" + domain);
    }

    public String display() { return display; }
    public String key() { return key; }

    @Override
    public String toString() { return "EmailAddress[redacted]"; }
}
