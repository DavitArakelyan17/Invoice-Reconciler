package com.example.reconciler.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Deliberately small authentication: an API key per role in the X-API-Key header (keys from configuration/environment).
 * Roles and segregation of duties:
 *   OPERATOR - imports, master data, starting/resuming runs, rule configs, plus all reads
 *   REVIEWER - resolving review cases, plus all reads
 *   AUDITOR  - read-only
 * Writes by one role are rejected for the others (403). Not a replacement for OAuth/SSO: see "Security" in the report.
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String ACTOR_ATTRIBUTE = "reconciler.actor";

    private final boolean enabled;
    private final String operatorKey, reviewerKey, auditorKey;

    public ApiKeyFilter(@Value("${reconciler.security.enabled:true}") boolean enabled,
                        @Value("${reconciler.security.operator-key:}") String operatorKey,
                        @Value("${reconciler.security.reviewer-key:}") String reviewerKey,
                        @Value("${reconciler.security.auditor-key:}") String auditorKey) {
        this.enabled = enabled;
        this.operatorKey = operatorKey;
        this.reviewerKey = reviewerKey;
        this.auditorKey = auditorKey;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !enabled || !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String key = req.getHeader("X-API-Key");
        String role = key == null ? null : matches(key, operatorKey) ? "OPERATOR" : matches(key, reviewerKey) ? "REVIEWER" : matches(key, auditorKey) ? "AUDITOR" : null;
        if (role == null) {
            reject(res, 401, "Missing or invalid X-API-Key");
            return;
        }
        boolean read = req.getMethod().equals("GET") || req.getMethod().equals("HEAD");
        boolean reviewWrite = req.getRequestURI().startsWith("/api/v1/review-cases/");
        boolean allowed = read || (reviewWrite ? role.equals("REVIEWER") : role.equals("OPERATOR"));
        if (!allowed) {
            reject(res, 403, "Role " + role + " may not " + req.getMethod() + " " + req.getRequestURI());
            return;
        }
        req.setAttribute(ACTOR_ATTRIBUTE, role.toLowerCase());
        chain.doFilter(req, res);
    }

    private static boolean matches(String given, String expected) {
        return !expected.isEmpty() && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }

    private static void reject(HttpServletResponse res, int status, String message) throws IOException {
        res.setStatus(status);
        res.setContentType("application/problem+json");
        res.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + message.replace("\"", "'") + "\"}");
    }
}
