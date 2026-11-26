package com.keirogrid.support;

import com.keirogrid.identity.service.IdentityRateLimiter;
import com.keirogrid.identity.service.IdentityService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SupportService {
    private static final int PAGE_SIZE = 20;
    private static final int MESSAGE_LIMIT = 200;
    private static final String SELECT_TICKET = """
            SELECT t.*,u.display_name AS owner_name FROM support_tickets t
            JOIN users u ON u.id=t.owner_id
            """;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final IdentityService identity;
    private final IdentityRateLimiter limits;

    public SupportService(JdbcTemplate db, PlatformTransactionManager manager,
            IdentityService identity, IdentityRateLimiter limits) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.identity = identity;
        this.limits = limits;
    }

    public TicketPage list(UUID actor, boolean admin, String filter, int page) {
        requireActor(actor, admin);
        if (page < 0 || page > 1000) throw new IllegalArgumentException("Invalid page");
        validateFilter(filter);
        List<Ticket> rows = admin
                ? db.query(SELECT_TICKET + " WHERE (?='' OR t.status=?) ORDER BY t.updated_at DESC,t.id LIMIT ? OFFSET ?",
                        this::ticketRow, filter, filter, PAGE_SIZE + 1, page * PAGE_SIZE)
                : db.query(SELECT_TICKET + " WHERE t.owner_id=? AND (?='' OR t.status=?) ORDER BY t.updated_at DESC,t.id LIMIT ? OFFSET ?",
                        this::ticketRow, actor, filter, filter, PAGE_SIZE + 1, page * PAGE_SIZE);
        return new TicketPage(List.copyOf(rows.subList(0, Math.min(PAGE_SIZE, rows.size()))), page, rows.size() > PAGE_SIZE);
    }

    public ThreadView thread(UUID actor, boolean admin, UUID id, UUID requestId) {
        requireActor(actor, admin);
        var ticket = accessible(actor, admin, id, false);
        var messages = db.query("SELECT id,from_support,body,created_at FROM support_messages WHERE ticket_id=? ORDER BY created_at,id LIMIT ?",
                (r, n) -> new Message(r.getObject("id", UUID.class), r.getBoolean("from_support"),
                        r.getString("body"), r.getObject("created_at", OffsetDateTime.class)), id, MESSAGE_LIMIT);
        if (admin) audit(actor, id, "SUPPORT_VIEWED", requestId);
        return new ThreadView(ticket, messages);
    }

    public UUID create(UUID actor, String rawSubject, String rawCategory, String rawBody, UUID requestId) {
        requireActor(actor, false);
        String subject = text(rawSubject, 3, 120, false);
        String body = text(rawBody, 10, 4000, true);
        Category category = category(rawCategory);
        if (!limits.support(actor, true)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        return tx.execute(transaction -> {
            UUID id = UUID.randomUUID();
            db.update("INSERT INTO support_tickets(id,owner_id,subject,category) VALUES (?,?,?,?)",
                    id, actor, subject, category.name());
            message(id, actor, false, body);
            audit(actor, id, "SUPPORT_CREATED", requestId);
            return id;
        });
    }

    public void reply(UUID actor, boolean admin, UUID id, String rawBody, UUID requestId) {
        requireActor(actor, admin);
        String body = text(rawBody, 1, 4000, true);
        // Check ownership before consuming quotas or revealing any thread metadata.
        accessible(actor, admin, id, false);
        if (!limits.support(actor, false)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        tx.executeWithoutResult(transaction -> {
            accessible(actor, admin, id, true);
            if (db.queryForObject("SELECT count(*) FROM support_messages WHERE ticket_id=?", Long.class, id) >= MESSAGE_LIMIT) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Message limit reached");
            }
            message(id, actor, admin, body);
            db.update("UPDATE support_tickets SET status=?,version=version+1,updated_at=now() WHERE id=?",
                    admin ? Status.WAITING_CUSTOMER.name() : Status.OPEN.name(), id);
            audit(actor, id, "SUPPORT_REPLIED", requestId);
        });
    }

    public void changeStatus(UUID actor, UUID id, String rawStatus, long version, UUID requestId) {
        requireActor(actor, true);
        Status status = status(rawStatus);
        tx.executeWithoutResult(transaction -> {
            var ticket = accessible(actor, true, id, true);
            if (ticket.version() != version) throw new ResponseStatusException(HttpStatus.CONFLICT);
            if (ticket.status() == status) return;
            db.update("UPDATE support_tickets SET status=?,version=version+1,updated_at=now() WHERE id=?",
                    status.name(), id);
            audit(actor, id, "SUPPORT_STATUS_CHANGED", requestId);
        });
    }

    private IdentityService.User requireActor(UUID actor, boolean admin) {
        var user = identity.byId(actor);
        if (user == null || !user.status().equals("ACTIVE")
                || (admin ? !user.role().equals("ADMIN") || !user.mfa() : !user.role().equals("USER"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return user;
    }

    private Ticket accessible(UUID actor, boolean admin, UUID id, boolean lock) {
        var rows = admin
                ? db.query(SELECT_TICKET + " WHERE t.id=?" + (lock ? " FOR UPDATE OF t" : ""), this::ticketRow, id)
                : db.query(SELECT_TICKET + " WHERE t.id=? AND t.owner_id=?" + (lock ? " FOR UPDATE OF t" : ""), this::ticketRow, id, actor);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.getFirst();
    }

    private void message(UUID ticket, UUID actor, boolean admin, String body) {
        db.update("INSERT INTO support_messages(id,ticket_id,sender_id,from_support,body) VALUES (?,?,?,?,?)",
                UUID.randomUUID(), ticket, actor, admin, body);
    }

    private void audit(UUID actor, UUID ticket, String action, UUID requestId) {
        db.update("INSERT INTO audit_events(id,occurred_at,actor_id,action,target_type,target_id,result,request_id) VALUES (?,now(),?,?,'SUPPORT',?,'SUCCESS',?)",
                UUID.randomUUID(), actor, action, ticket, requestId);
    }

    private Ticket ticketRow(ResultSet row, int index) throws SQLException {
        return new Ticket(row.getObject("id", UUID.class), row.getString("owner_name"), row.getString("subject"),
                Category.valueOf(row.getString("category")), Status.valueOf(row.getString("status")), row.getLong("version"),
                row.getObject("created_at", OffsetDateTime.class), row.getObject("updated_at", OffsetDateTime.class));
    }

    private static String text(String raw, int minimum, int maximum, boolean multiline) {
        if (raw == null) throw new IllegalArgumentException("Missing text");
        String value = raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        int length = value.codePointCount(0, value.length());
        if (length < minimum || length > maximum || value.codePoints().anyMatch(code ->
                Character.isISOControl(code) && !(multiline && (code == '\n' || code == '\t')))) {
            throw new IllegalArgumentException("Invalid text");
        }
        return value;
    }

    private static Category category(String value) {
        try { return Category.valueOf(value == null ? "" : value); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Invalid category"); }
    }
    private static Status status(String value) {
        try { return Status.valueOf(value == null ? "" : value); }
        catch (IllegalArgumentException ex) { throw new IllegalArgumentException("Invalid status"); }
    }
    private static void validateFilter(String filter) {
        if (filter == null) throw new IllegalArgumentException("Invalid filter");
        if (!filter.isEmpty()) status(filter);
    }

    public enum Category {
        QUESTION("Вопрос"), COMPLAINT("Жалоба"), PAYMENT("Счёт или платёж"), ACCOUNT("Аккаунт и доступ"), OTHER("Другое");
        private final String label;
        Category(String label) { this.label = label; }
        public String getLabel() { return label; }
    }
    public enum Status {
        OPEN("Новое"), IN_PROGRESS("В работе"), WAITING_CUSTOMER("Ожидает вашего ответа"), RESOLVED("Решено");
        private final String label;
        Status(String label) { this.label = label; }
        public String getLabel() { return label; }
    }
    public record Ticket(UUID id, String ownerName, String subject, Category category, Status status,
                         long version, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
    public record Message(UUID id, boolean fromSupport, String body, OffsetDateTime createdAt) {}
    public record ThreadView(Ticket ticket, List<Message> messages) {}
    public record TicketPage(List<Ticket> items, int page, boolean hasNext) {}
}
