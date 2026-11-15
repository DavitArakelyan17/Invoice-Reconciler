package com.example.reconciler.repo;

import com.example.reconciler.engine.FxRateProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Stored, auditable FX rates. Policy (documented, tested): the latest rate effective at the END of the payment's value date,
 * not older than reconciler.fx.max-age-days (default 7) - otherwise no rate (the engine then sends the payment to review).
 * The inverse of a stored rate is used when only the opposite pair exists: 1/rate at 12 decimals, HALF_EVEN.
 */
@Repository
public class FxRepository implements FxRateProvider {

    private static final int INVERSE_SCALE = 12;

    private final JdbcTemplate jdbc;
    private final int maxAgeDays;

    public FxRepository(JdbcTemplate jdbc, @Value("${reconciler.fx.max-age-days:7}") int maxAgeDays) {
        this.jdbc = jdbc;
        this.maxAgeDays = maxAgeDays;
    }

    @Override
    public Optional<Quote> find(Currency from, Currency to, LocalDate asOf) {
        var upper = asOf.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var lower = asOf.minusDays(maxAgeDays).atStartOfDay().toInstant(ZoneOffset.UTC);
        String sql = "SELECT id, rate, source FROM fx_rate WHERE base_currency = ? AND quote_currency = ? "
                + "AND effective_at < ? AND effective_at >= ? ORDER BY effective_at DESC LIMIT 1";
        List<Quote> direct = jdbc.query(sql, (rs, n) -> new Quote(rs.getLong(1), rs.getBigDecimal(2), rs.getString(3)),
                from.getCurrencyCode(), to.getCurrencyCode(), java.sql.Timestamp.from(upper), java.sql.Timestamp.from(lower));
        if (!direct.isEmpty()) return Optional.of(direct.get(0));
        List<Quote> inverse = jdbc.query(sql, (rs, n) -> new Quote(rs.getLong(1),
                        BigDecimal.ONE.divide(rs.getBigDecimal(2), INVERSE_SCALE, RoundingMode.HALF_EVEN), rs.getString(3) + " (inverse)"),
                to.getCurrencyCode(), from.getCurrencyCode(), java.sql.Timestamp.from(upper), java.sql.Timestamp.from(lower));
        return inverse.isEmpty() ? Optional.empty() : Optional.of(inverse.get(0));
    }
}
