package com.keirogrid.notification;

import com.keirogrid.identity.domain.EmailAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Properties;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;

/** Explicit, one-message operator check. Does not start the application or access its database. */
public final class SmtpDeliveryProbe {
    private SmtpDeliveryProbe() {}

    public static void main(String[] args) {
        try {
            Path settings = Path.of("/run/secrets/smtp_settings");
            Path password = Path.of("/run/secrets/smtp_password");
            if (Files.size(settings) > 16384 || Files.size(password) > 4096) throw new IllegalArgumentException();
            var values = new Properties();
            try (var reader = Files.newBufferedReader(settings, StandardCharsets.UTF_8)) { values.load(reader); }
            var sender = configuredSender(values, Files.readString(password, StandardCharsets.UTF_8));
            String from = EmailAddress.parse(values.getProperty("from")).display();
            String recipient = EmailAddress.parse(values.getProperty("recipient")).display();
            byte[] random = new byte[12]; new SecureRandom().nextBytes(random);
            String code = HexFormat.of().formatHex(random);
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from); helper.setTo(recipient);
            helper.setSubject("Проверка доставки KeiroGrid");
            helper.setText("Проверка доставки KeiroGrid. Код проверки: " + code,
                    "<!DOCTYPE html><html lang=\"ru\"><meta charset=\"UTF-8\"><h1>KeiroGrid</h1>"
                    + "<p>Проверка доставки. Код проверки: <strong>" + code + "</strong></p></html>");
            sender.send(message);
            System.out.println("SMTP_ACCEPTED " + code);
        } catch (Exception ex) {
            // SMTP exceptions may embed credentials, addresses and provider responses. Never print them.
            System.err.println("SMTP_CHECK_FAILED: verify provider settings, app password, TLS and network locally.");
            System.exit(1);
        }
    }

    static JavaMailSenderImpl configuredSender(Properties values, String password) {
        String host = values.getProperty("host", "");
        if (host.length() > 253 || !host.matches("[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?")
                || host.contains("..") || password == null || password.isBlank() || password.length() > 4096
                || password.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid SMTP configuration");
        int port = Integer.parseInt(values.getProperty("port", "0"));
        String mode = values.getProperty("tls", "");
        if (port < 1 || port > 65535 || !mode.equals("STARTTLS") && !mode.equals("IMPLICIT")) throw new IllegalArgumentException("TLS is required");
        String username = values.getProperty("username", "");
        if (username.isBlank() || username.length() > 254 || username.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid SMTP account");
        var sender = new JavaMailSenderImpl();
        sender.setHost(host); sender.setPort(port); sender.setUsername(username); sender.setPassword(password);
        var options = sender.getJavaMailProperties();
        options.setProperty("mail.smtp.auth", "true");
        options.setProperty("mail.smtp.localhost", "localhost");
        options.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        options.setProperty("mail.smtp.ssl.protocols", "TLSv1.3 TLSv1.2");
        options.setProperty("mail.smtp.ssl.enable", Boolean.toString(mode.equals("IMPLICIT")));
        options.setProperty("mail.smtp.starttls.enable", Boolean.toString(mode.equals("STARTTLS")));
        options.setProperty("mail.smtp.starttls.required", Boolean.toString(mode.equals("STARTTLS")));
        for (String timeout : new String[]{"connectiontimeout", "timeout", "writetimeout"}) options.setProperty("mail.smtp." + timeout, "10000");
        return sender;
    }
}
