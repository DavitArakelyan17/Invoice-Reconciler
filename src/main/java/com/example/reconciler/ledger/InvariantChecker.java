package com.example.reconciler.ledger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Runs sql/invariants.sql: every returned row is a violated financial invariant. Healthy = empty list. */
@Component
public class InvariantChecker {

    private final JdbcTemplate jdbc;
    private final String sql;

    public InvariantChecker(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        try (InputStream in = getClass().getResourceAsStream("/sql/invariants.sql")) {
            if (in == null) throw new IllegalStateException("sql/invariants.sql not found on classpath");
            this.sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<String> violations() {
        List<String> out = new ArrayList<>();
        jdbc.query(sql, rs -> { out.add(rs.getString(1) + ":" + rs.getLong(2)); });
        return out;
    }
}
