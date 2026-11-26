package com.keirogrid.identity.service;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.UUID;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;

@Service
public class IdentitySessionService {
    private final IdentityService identity;
    private final RedisIndexedSessionRepository sessions;
    private final byte[] handleKey;

    public IdentitySessionService(IdentityService identity, RedisIndexedSessionRepository sessions, IdentitySecrets secrets) {
        this.identity = identity;
        this.sessions = sessions;
        handleKey = secrets.rateKey();
    }

    public void signIn(HttpServletRequest request, IdentityService.User user) {
        Object requestId=request.getAttribute("requestId");
        identity.recordLogin(user.id(),requestId instanceof String value ? UUID.fromString(value) : UUID.randomUUID());
        var old = request.getSession(false);
        if (old != null) old.invalidate();
        var session = request.getSession(true);
        request.changeSessionId();
        long now = Instant.now().getEpochSecond();
        session.setAttribute("userId", user.id().toString());
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, user.id().toString());
        session.setAttribute("securityVersion", user.version());
        session.setAttribute("createdAt", now);
        session.setAttribute("authenticatedAt", now);
        session.setAttribute("mfaComplete", true);
        String agent = request.getHeader("User-Agent");
        String device = agent == null ? "Browser" : agent.replaceAll("\\p{Cntrl}", "");
        session.setAttribute("device", device.substring(0, Math.min(128, device.length())));
        session.setMaxInactiveInterval(user.role().equals("ADMIN") ? 900 : 1800);
    }

    public IdentityService.User current(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute("userId") instanceof String id)) return null;
        try {
            var user = identity.byId(UUID.fromString(id));
            Object created = session.getAttribute("createdAt");
            boolean valid = user != null && user.status().equals("ACTIVE")
                    && (!user.role().equals("ADMIN") || user.mfa())
                    && Long.valueOf(user.version()).equals(session.getAttribute("securityVersion"))
                    && Boolean.TRUE.equals(session.getAttribute("mfaComplete")) && created instanceof Long
                    && (Long) created <= Instant.now().getEpochSecond()
                    && Instant.now().getEpochSecond() - (Long) created < (user.role().equals("ADMIN") ? 14400 : 43200);
            if (!valid) { session.invalidate(); return null; }
            return user;
        } catch (IllegalArgumentException ex) { session.invalidate(); return null; }
    }

    public void revokeAll(UUID user) {
        sessions.findByPrincipalName(user.toString()).keySet().forEach(sessions::deleteById);
    }

    public void signOut(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }

    public java.util.List<SessionView> list(UUID user, String currentId) {
        return sessions.findByPrincipalName(user.toString()).values().stream()
                .map(session -> new SessionView(handle(user, session.getId()), session.getId().equals(currentId),
                        session.getCreationTime(), session.getLastAccessedTime(), session.getAttribute("device")))
                .sorted(java.util.Comparator.comparing(SessionView::lastAccessed).reversed()).toList();
    }

    public boolean revoke(UUID user, String handle, HttpServletRequest request) {
        if (handle == null || !handle.matches("[a-f0-9]{64}")) return false;
        for (var session : sessions.findByPrincipalName(user.toString()).values()) {
            if (java.security.MessageDigest.isEqual(handle(user, session.getId()).getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    handle.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                if (request.getSession(false) != null && request.getSession(false).getId().equals(session.getId())) signOut(request);
                else sessions.deleteById(session.getId());
                sessionAudit(user,false,request);
                return true;
            }
        }
        return false;
    }

    public void revokeOthers(UUID user, HttpServletRequest request) {
        String current = request.getSession(false).getId();
        sessions.findByPrincipalName(user.toString()).keySet().stream().filter(id -> !id.equals(current)).forEach(sessions::deleteById);
        sessionAudit(user,true,request);
    }

    private void sessionAudit(UUID user,boolean others,HttpServletRequest request){Object id=request.getAttribute("requestId");identity.recordSessionRevocation(user,others,id instanceof String text?UUID.fromString(text):UUID.randomUUID());}

    private String handle(UUID user, String id) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(handleKey, "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(("session-management:" + user + ":" + id)
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException("Session management unavailable"); }
    }

    public record SessionView(String handle, boolean current, Instant created, Instant lastAccessed, String device) {}
}
