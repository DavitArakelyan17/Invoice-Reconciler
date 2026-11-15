package com.example.reconciler.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

class MoneyTest {

    private static final Currency EUR = Currency.getInstance("EUR");
    private static final Currency JPY = Currency.getInstance("JPY");
    private static final Currency KWD = Currency.getInstance("KWD");

    @Test
    void minorUnitsRespectCurrencyDecimals() {
        assertThat(Money.of("12.34", "EUR").minorUnits()).isEqualTo(1234);
        assertThat(Money.of("1234", "JPY").minorUnits()).isEqualTo(1234);
        assertThat(Money.of("1.234", "KWD").minorUnits()).isEqualTo(1234);
    }

    @Test
    void ofMinorRoundTrips() {
        assertThat(Money.ofMinor(1234, EUR).amount()).isEqualByComparingTo("12.34");
        assertThat(Money.ofMinor(1234, JPY).amount()).isEqualByComparingTo("1234");
        assertThat(Money.ofMinor(1234, KWD).amount()).isEqualByComparingTo("1.234");
    }

    @Test
    void equalsIgnoresInputScale() {
        assertThat(Money.of("10.5", "EUR")).isEqualTo(Money.of("10.50", "EUR"));
        assertThat(Money.of("10.500", "EUR")).isEqualTo(Money.of("10.5", "EUR")); // trailing zeros are harmless
    }

    @Test
    void excessPrecisionIsRejectedNotRounded() {
        assertThatThrownBy(() -> Money.of("10.001", "EUR")).isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Money.of("10.5", "JPY")).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void arithmeticIsExactUnlikeDouble() {
        Money sum = Money.of("0.10", "EUR").plus(Money.of("0.20", "EUR"));
        assertThat(sum).isEqualTo(Money.of("0.30", "EUR")); // 0.1 + 0.2 != 0.3 with double
        assertThat(Money.of("1.00", "EUR").minus(Money.of("0.01", "EUR"))).isEqualTo(Money.of("0.99", "EUR"));
    }

    @Test
    void mixingCurrenciesThrows() {
        Money eur = Money.of("1.00", "EUR");
        Money usd = Money.of("1.00", "USD");
        assertThatThrownBy(() -> eur.plus(usd)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> eur.compareTo(usd)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void explicitRoundingIsHalfEven() {
        assertThat(Money.ofRounded(new BigDecimal("0.125"), EUR)).isEqualTo(Money.of("0.12", "EUR"));
        assertThat(Money.ofRounded(new BigDecimal("0.135"), EUR)).isEqualTo(Money.of("0.14", "EUR"));
        assertThat(Money.ofRounded(new BigDecimal("2.5"), JPY)).isEqualTo(Money.of("2", "JPY"));
    }

    @Test
    void signAndMin() {
        assertThat(Money.of("5.00", "EUR").isPositive()).isTrue();
        assertThat(Money.zero(EUR).isZero()).isTrue();
        assertThat(Money.of("-1.00", "EUR").isNegative()).isTrue();
        assertThat(Money.of("5.00", "EUR").min(Money.of("3.00", "EUR"))).isEqualTo(Money.of("3.00", "EUR"));
    }

    @Test
    void currencyCodesAreStrict() {
        assertThatThrownBy(() -> CurrencyUnits.parse("eur")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CurrencyUnits.parse("EURO")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CurrencyUnits.parse("ZZZ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CurrencyUnits.parse(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of("1", "XXX")).isInstanceOf(IllegalArgumentException.class); // no minor unit
    }
}
