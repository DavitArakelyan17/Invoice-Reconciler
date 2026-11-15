package com.example.reconciler.common;

import java.util.Currency;
import java.util.regex.Pattern;

/** Currency helper: ISO 4217 validation and minor-unit (fraction digit) lookup. */
public final class CurrencyUnits {

    private static final Pattern ISO_CODE = Pattern.compile("[A-Z]{3}");

    private CurrencyUnits() {}

    /** Parses a strict, upper-case 3-letter ISO 4217 code. No trimming, no case folding: bad data must be rejected, not repaired. */
    public static Currency parse(String code) {
        if (code == null || !ISO_CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("Invalid ISO 4217 currency code: " + code);
        }
        try {
            return Currency.getInstance(code);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown ISO 4217 currency code: " + code, e);
        }
    }

    /** Number of decimal places of the currency's minor unit (JPY=0, EUR=2, KWD=3). */
    public static int fractionDigits(Currency currency) {
        int digits = currency.getDefaultFractionDigits();
        if (digits < 0) { // pseudo-currencies such as XXX or XAU have no minor unit
            throw new IllegalArgumentException("Currency has no minor unit: " + currency.getCurrencyCode());
        }
        return digits;
    }
}
