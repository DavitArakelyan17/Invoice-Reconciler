package com.example.reconciler.repo;

import com.example.reconciler.engine.RuleConfig;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Rule configurations are immutable, numbered versions: a run stores the version it used, so any decision can be reproduced. */
@Repository
public class RuleConfigRepository {

    private final JdbcTemplate jdbc;

    public RuleConfigRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public long save(RuleConfig c, String createdBy, String description) {
        Long id = jdbc.queryForObject("INSERT INTO rule_config_version (created_by, description, auto_threshold, review_threshold, margin, "
                        + "candidate_cap, due_grace_days, name_fuzzy_min, multi_invoice_enabled, multi_invoice_max, fx_enabled, fx_tolerance_bps) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class,
                createdBy, description, c.autoThreshold(), c.reviewThreshold(), c.margin(), c.candidateCap(), c.dueGraceDays(),
                c.nameFuzzyMin(), c.multiInvoiceEnabled(), c.multiInvoiceMaxSize(), c.fxEnabled(), c.fxToleranceBps());
        Set<String> codes = new HashSet<>(c.weights().keySet());
        codes.addAll(c.disabledRules());
        for (String code : codes) {
            jdbc.update("INSERT INTO rule_weight (config_id, rule_code, weight, disabled) VALUES (?,?,?,?)",
                    id, code, c.weight(code), c.disabledRules().contains(code));
        }
        return id;
    }

    public RuleConfig load(long id) {
        Map<String, Integer> weights = new HashMap<>();
        Set<String> disabled = new HashSet<>();
        jdbc.query("SELECT rule_code, weight, disabled FROM rule_weight WHERE config_id = ?", rs -> {
            weights.put(rs.getString(1), rs.getInt(2));
            if (rs.getBoolean(3)) disabled.add(rs.getString(1));
        }, id);
        return jdbc.queryForObject("SELECT auto_threshold, review_threshold, margin, candidate_cap, due_grace_days, name_fuzzy_min, "
                        + "multi_invoice_enabled, multi_invoice_max, fx_enabled, fx_tolerance_bps FROM rule_config_version WHERE id = ?",
                (rs, n) -> new RuleConfig(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getDouble(6),
                        rs.getBoolean(7), rs.getInt(8), rs.getBoolean(9), rs.getInt(10), weights, disabled), id);
    }

    /** Newest version, or version 1 created from RuleConfig.defaults() when none exists yet. */
    @Transactional
    public long latestOrCreateDefault() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM rule_config_version ORDER BY id DESC LIMIT 1", Long.class);
        return ids.isEmpty() ? save(RuleConfig.defaults(), "system", "default configuration") : ids.get(0);
    }
}
