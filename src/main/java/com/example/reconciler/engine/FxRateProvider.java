package com.example.reconciler.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Optional;

/**
 * Source of auditable exchange rates. Implementations return a rate already oriented from -> to
 * (units of 'to' per 1 unit of 'from'), and the id of the stored rate row that justifies it.
 */
public interface FxRateProvider {

    record Quote(long rateId, BigDecimal rate, String source) {}

    /** Latest rate effective on or before the date; empty when none exists (the engine then sends the payment to review). */
    Optional<Quote> find(Currency from, Currency to, LocalDate asOf);

    /** Provider used when FX is disabled: never has a rate. */
    FxRateProvider NONE = (from, to, asOf) -> Optional.empty();
}
