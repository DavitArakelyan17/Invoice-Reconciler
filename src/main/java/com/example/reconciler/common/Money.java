package com.example.reconciler.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Immutable monetary amount. Invariants (checked in the constructor):
 *  - amount is never null and never a binary floating-point value (BigDecimal only);
 *  - amount has at most the currency's minor-unit digits (no silent rounding);
 *  - amount is stored with exactly that scale, so equals() is reliable (10.5 EUR == 10.50 EUR).
 * Arithmetic between different currencies throws: currencies are never mixed implicitly.
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    /** Rounding policy for the whole project (decision D6/A5). Used only where rounding is explicit (e.g. FX in M10). */
    public static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        int digits = CurrencyUnits.fractionDigits(currency);
        if (amount.scale() > digits && amount.stripTrailingZeros().scale() > digits) {
            throw new ArithmeticException("Amount " + amount.toPlainString() + " has more than " + digits
                    + " decimal places for " + currency.getCurrencyCode());
        }
        amount = amount.setScale(digits, ROUNDING); // only pads zeros here; precision loss was rejected above
    }

    public static Money of(String amount, String currencyCode) {
        return new Money(new BigDecimal(amount), CurrencyUnits.parse(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    /** Builds a Money from an integer number of minor units (cents). */
    public static Money ofMinor(long minorUnits, Currency currency) {
        return new Money(BigDecimal.valueOf(minorUnits, CurrencyUnits.fractionDigits(currency)), currency);
    }

    /** Explicit rounding entry point for computed values (e.g. converted amounts). Always HALF_EVEN. */
    public static Money ofRounded(BigDecimal value, Currency currency) {
        return new Money(value.setScale(CurrencyUnits.fractionDigits(currency), ROUNDING), currency);
    }

    /** Amount as an exact integer number of minor units; this is what the database stores. */
    public long minorUnits() {
        return amount.unscaledValue().longValueExact();
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public Money abs() {
        return new Money(amount.abs(), currency);
    }

    public Money min(Money other) {
        return compareTo(other) <= 0 ? this : other;
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    /** Compares amounts of the SAME currency only; throws otherwise. Never use BigDecimal.equals for money. */
    @Override
    public int compareTo(Money other) {
        requireSameCurrency(other);
        return amount.compareTo(other.amount);
    }

    private void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Currency mismatch: " + currency.getCurrencyCode()
                    + " vs " + other.currency.getCurrencyCode());
        }
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }
}
