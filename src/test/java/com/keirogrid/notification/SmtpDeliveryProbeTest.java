package com.keirogrid.notification;

import java.util.Properties;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class SmtpDeliveryProbeTest {
    @Test
    void neverSendsAuthenticationOrMailWhenServerOmitsStartTls() throws Exception {
        try (var server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
                var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            server.setSoTimeout(5000);
            var received = executor.submit(() -> {
                var commands = new java.util.ArrayList<String>();
                try (var socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
                    var writer = new java.io.PrintWriter(socket.getOutputStream(), true, java.nio.charset.StandardCharsets.US_ASCII);
                    writer.print("220 local.test ESMTP\r\n"); writer.flush();
                    for (String line; (line = reader.readLine()) != null;) {
                        commands.add(line);
                        if (line.startsWith("EHLO")) writer.print("250-local.test\r\n250 AUTH LOGIN PLAIN\r\n");
                        else if (line.equals("QUIT")) { writer.print("221 Bye\r\n"); writer.flush(); break; }
                        else writer.print("500 Not allowed\r\n");
                        writer.flush();
                    }
                }
                return commands;
            });
            var values = settings("STARTTLS");
            values.setProperty("host", server.getInetAddress().getHostAddress());
            values.setProperty("port", Integer.toString(server.getLocalPort()));
            var sender = SmtpDeliveryProbe.configuredSender(values, "synthetic SMTP credential");
            var message = new org.springframework.mail.SimpleMailMessage();
            message.setFrom("sender@example.invalid"); message.setTo("recipient@example.invalid"); message.setText("Synthetic TLS downgrade test");
            assertThatThrownBy(() -> sender.send(message)).isInstanceOf(org.springframework.mail.MailException.class);
            var commands = received.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(commands).anyMatch(line -> line.startsWith("EHLO"))
                    .noneMatch(line -> line.startsWith("AUTH") || line.startsWith("MAIL") || line.startsWith("RCPT"));
        }
    }

    private Properties settings(String tls) {
        var values = new Properties();
        values.setProperty("host", "smtp.example.invalid");
        values.setProperty("port", "587");
        values.setProperty("username", "sender@example.invalid");
        values.setProperty("tls", tls);
        return values;
    }

    @Test
    void requiresTlsAndNameValidationWithoutTrustOverrides() {
        for (String mode : new String[]{"STARTTLS", "IMPLICIT"}) {
            var sender = SmtpDeliveryProbe.configuredSender(settings(mode), "synthetic SMTP credential");
            var options = sender.getJavaMailProperties();
            assertThat(options).containsEntry("mail.smtp.auth", "true")
                    .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                    .containsEntry("mail.smtp.starttls.required", Boolean.toString(mode.equals("STARTTLS")))
                    .containsEntry("mail.smtp.starttls.enable", Boolean.toString(mode.equals("STARTTLS")))
                    .containsEntry("mail.smtp.ssl.enable", Boolean.toString(mode.equals("IMPLICIT")))
                    .doesNotContainKeys("mail.smtp.ssl.trust", "mail.smtp.ssl.socketFactory", "mail.debug");
        }
    }

    @Test
    void rejectsDowngradesAndMalformedOperatorInputs() {
        assertThatIllegalArgumentException().isThrownBy(() -> SmtpDeliveryProbe.configuredSender(settings("PLAIN"), "synthetic credential"));
        var values = settings("STARTTLS");
        values.setProperty("host", "smtp.example.invalid\r\nInjected: value");
        assertThatIllegalArgumentException().isThrownBy(() -> SmtpDeliveryProbe.configuredSender(values, "synthetic credential"));
        assertThatIllegalArgumentException().isThrownBy(() -> SmtpDeliveryProbe.configuredSender(settings("STARTTLS"), "bad\ncredential"));
        var invalidPort = settings("STARTTLS"); invalidPort.setProperty("port", "0");
        assertThatIllegalArgumentException().isThrownBy(() -> SmtpDeliveryProbe.configuredSender(invalidPort, "synthetic credential"));
    }
}
