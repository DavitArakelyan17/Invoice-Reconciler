package com.example.reconciler.ledger;

import com.example.reconciler.common.FlatJson;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Writes immutable audit events. Participates in the caller's transaction, so an audit row exists iff the action committed. */
@Service
public class AuditService {

    private final JdbcTemplate jdbc;

    public AuditService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String actor, String eventType, String entityType, Long entityId, Long runId, Map<String, String> payload) {
        jdbc.update("INSERT INTO audit_event (actor, event_type, entity_type, entity_id, run_id, payload) VALUES (?,?,?,?,?,?::jsonb)",
                ps -> {
                    ps.setString(1, actor);
                    ps.setString(2, eventType);
                    ps.setString(3, entityType);
                    PostingService.setLong(ps, 4, entityId);
                    PostingService.setLong(ps, 5, runId);
                    ps.setString(6, FlatJson.write(payload));
                });
    }
}
