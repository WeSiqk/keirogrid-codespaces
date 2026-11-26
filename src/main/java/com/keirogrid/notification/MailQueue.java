package com.keirogrid.notification;

import com.keirogrid.identity.service.IdentitySecrets;
import com.keirogrid.platform.configuration.SiteProperties;
import com.keirogrid.platform.security.EncryptedPayload;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable, leased, at-least-once SMTP delivery. No decrypted payload enters logs. */
@Service
public class MailQueue {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final IdentitySecrets secrets;
    private final JavaMailSender sender;
    private final SiteProperties site;
    private final org.springframework.core.env.Environment environment;

    public MailQueue(JdbcTemplate db, PlatformTransactionManager manager, IdentitySecrets secrets,
            JavaMailSender sender, SiteProperties site, org.springframework.core.env.Environment environment) {
        this.db = db;
        transactions = new TransactionTemplate(manager);
        this.secrets = secrets;
        this.sender = sender;
        this.site = site;
        this.environment = environment;
    }

    // Caller holds the identity transaction lock and enqueues within its transaction.
    public boolean hasCapacity() {
        return hasCapacity(1);
    }
    public boolean hasCapacity(int required) {
        return db.queryForObject("SELECT count(*) FROM mail_jobs WHERE status IN ('READY','CLAIMED')", Long.class) <= 10000-required;
    }

    public void enqueue(String template, String recipient, String link, UUID tokenId, UUID userId, Instant expires) {
        UUID id = UUID.randomUUID();
        var encrypted = secrets.cipher().encrypt("MAIL_JOB", id, (recipient + "\n" + link).getBytes(StandardCharsets.UTF_8));
        db.update("""
                INSERT INTO mail_jobs(id,user_id,token_id,template_code,encrypted_payload,nonce,key_id,dedup_key,expires_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, id, userId, tokenId, template, encrypted.ciphertext(), encrypted.nonce(), encrypted.keyId(),
                template + ":" + (tokenId == null ? id : tokenId), java.sql.Timestamp.from(expires));
    }

    @Scheduled(fixedDelayString = "${keirogrid.mail.poll-delay-ms:1000}", initialDelay = 1500)
    public void scheduledDelivery() {
        if (!environment.getProperty("keirogrid.mail.worker-enabled", Boolean.class, true)) return;
        try { deliverOne(); }
        catch (org.springframework.dao.DataAccessException ex) {
            org.slf4j.LoggerFactory.getLogger(MailQueue.class).warn("Mail worker database unavailable");
        }
    }

    public boolean deliverOne() {
        Job job = transactions.execute(status -> {
            db.update("""
                    UPDATE mail_jobs SET status='EXPIRED', encrypted_payload=NULL, nonce=NULL, key_id=NULL,
                    lease_until=NULL, lease_owner=NULL WHERE status IN ('READY','CLAIMED') AND expires_at<=now()
                    """);
            var found = db.query("""
                    WITH picked AS (
                      SELECT id FROM mail_jobs WHERE expires_at>now() AND attempts<6
                        AND ((status='READY' AND due_at<=now()) OR (status='CLAIMED' AND lease_until<now()))
                      ORDER BY due_at,id FOR UPDATE SKIP LOCKED LIMIT 1
                    ) UPDATE mail_jobs j SET status='CLAIMED',lease_until=now()+interval '60 seconds',
                      lease_owner=?,attempts=attempts+1 FROM picked WHERE j.id=picked.id RETURNING j.*
                    """, this::mapJob, UUID.randomUUID());
            // A process can die after the final claim; these jobs must not remain stranded forever.
            db.update("""
                    UPDATE mail_jobs SET status='FAILED',encrypted_payload=NULL,nonce=NULL,key_id=NULL,
                      lease_until=NULL,lease_owner=NULL,last_error_code='ATTEMPTS_EXHAUSTED'
                    WHERE status='CLAIMED' AND attempts>=6 AND lease_until<now()
                    """);
            return found.isEmpty() ? null : found.getFirst();
        });
        if (job == null) return false;
        if (!current(job)) { finish(job, "EXPIRED", "STALE_TOKEN"); return true; }
        String[] payload;
        try {
            String plaintext = new String(secrets.cipher().decrypt("MAIL_JOB", job.id, job.payload), StandardCharsets.UTF_8);
            payload = plaintext.split("\n", -1);
            if (payload.length != 2 || payload[0].length() > 254 || payload[1].length() > 512
                    || payload[0].contains("\r") || payload[1].contains("\r")) throw new IllegalArgumentException();
            com.keirogrid.identity.domain.EmailAddress.parse(payload[0]);
            if (!payload[1].isEmpty() && !payload[1].startsWith(site.publicBaseUrl().toString().replaceAll("/$", "") + "/auth/")) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) { finish(job, "FAILED", "PAYLOAD_INVALID"); return true; }
        try {
            var message = sender.createMimeMessage();
            var helper = new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(site.smtpFrom());
            helper.setTo(payload[0]);
            String subject = switch (job.template) {
                case "REGISTRATION" -> "Завершите регистрацию в KeiroGrid";
                case "PASSWORD_RESET" -> "Восстановление пароля KeiroGrid";
                case "MFA_CHANGED" -> "Защита аккаунта KeiroGrid изменена";
                case "EMAIL_OLD" -> "Подтвердите смену адреса KeiroGrid со старой почты";
                case "EMAIL_NEW" -> "Подтвердите новый адрес KeiroGrid";
                case "EMAIL_CHANGED" -> "Адрес аккаунта KeiroGrid изменён";
                default -> "Пароль KeiroGrid изменён";
            };
            helper.setSubject(subject);
            String text=job.tokenId == null
                    ? subject + ". Все предыдущие сессии завершены. Если это были не вы, обратитесь в поддержку."
                    : subject + ".\n\nОткройте ссылку и заполните форму:\n" + payload[1]
                        + "\n\nСсылка одноразовая. Действует до " + job.expires + " (UTC). Если вы не запрашивали письмо, проигнорируйте его.";
            String escaped=org.springframework.web.util.HtmlUtils.htmlEscape(text);
            String action=job.tokenId==null?"":"<p><a href=\""+org.springframework.web.util.HtmlUtils.htmlEscape(payload[1])+"\">Продолжить в KeiroGrid</a></p>";
            helper.setText(text,"<!DOCTYPE html><html lang=\"ru\"><head><meta charset=\"UTF-8\"></head><body><h1>KeiroGrid</h1><p>"+escaped.replace("\n","<br>")+"</p>"+action+"</body></html>");
            // Stable ID helps mail servers deduplicate a retry after an ambiguous SMTP acknowledgement.
            message.setHeader("Message-ID", "<" + job.id + "@" + site.publicBaseUrl().getHost() + ">");
            sender.send(message);
            finish(job, "SENT", null);
        } catch (org.springframework.mail.MailException | jakarta.mail.MessagingException ex) {
            retry(job);
        }
        return true;
    }

    private boolean current(Job job) {
        if (job.tokenId == null) return true;
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM auth_tokens t
                  LEFT JOIN registration_requests r ON r.id=t.registration_id
                  LEFT JOIN users u ON u.id=t.user_id
                  LEFT JOIN email_change_requests e ON e.id=t.email_change_request_id
                  WHERE t.id=? AND t.consumed_at IS NULL AND t.expires_at>now()
                    AND ((t.purpose='REGISTRATION' AND r.completed_at IS NULL AND r.generation=t.generation)
                      OR (t.purpose='PASSWORD_RESET' AND u.status='ACTIVE' AND u.security_version=t.generation)
                      OR (t.purpose IN ('EMAIL_OLD','EMAIL_NEW') AND e.status='PENDING' AND e.expires_at>now()
                        AND e.security_version=t.generation AND u.security_version=t.generation AND u.status='ACTIVE')))
                """, Boolean.class, job.tokenId));
    }

    private void retry(Job job) {
        int[] delays = {30,120,300,600,900};
        if (job.attempts >= 6) { finish(job, "FAILED", "SMTP_UNAVAILABLE"); return; }
        int seconds = delays[job.attempts - 1];
        seconds += java.util.concurrent.ThreadLocalRandom.current().nextInt(Math.max(1, seconds / 5));
        if (!Instant.now().plusSeconds(seconds).isBefore(job.expires)) { finish(job, "EXPIRED", "RETRY_EXCEEDS_EXPIRY"); return; }
        db.update("""
                UPDATE mail_jobs SET status='READY',due_at=now()+(? * interval '1 second'),lease_until=NULL,
                  lease_owner=NULL,last_error_code='SMTP_UNAVAILABLE' WHERE id=? AND lease_owner=? AND status='CLAIMED'
                """, seconds, job.id, job.owner);
    }

    private void finish(Job job, String state, String error) {
        db.update("""
                UPDATE mail_jobs SET status=?,encrypted_payload=NULL,nonce=NULL,key_id=NULL,lease_until=NULL,
                  lease_owner=NULL,last_error_code=?,sent_at=CASE WHEN ?='SENT' THEN now() ELSE sent_at END
                WHERE id=? AND lease_owner=? AND status='CLAIMED'
                """, state, error, state, job.id, job.owner);
    }

    private Job mapJob(ResultSet row, int index) throws SQLException {
        return new Job(row.getObject("id", UUID.class), row.getObject("token_id", UUID.class),
                row.getString("template_code"), new EncryptedPayload(row.getString("key_id"), row.getBytes("nonce"),
                row.getBytes("encrypted_payload")), row.getObject("lease_owner", UUID.class), row.getInt("attempts"),
                row.getTimestamp("expires_at").toInstant());
    }

    private record Job(UUID id, UUID tokenId, String template, EncryptedPayload payload, UUID owner, int attempts, Instant expires) {
        @Override public String toString() { return "MailJob[redacted]"; }
    }
}
