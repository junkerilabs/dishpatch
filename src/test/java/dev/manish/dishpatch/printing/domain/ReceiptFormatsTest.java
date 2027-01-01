package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReceiptFormatsTest {

  @ParameterizedTest
  @CsvSource({
    "12.5, USD, $12.50",
    "1234.56, USD, '$1,234.56'",
    "8.50, EUR, €8.50",
    "1200, JPY, '¥1,200'"
  })
  void money_amountInItsCurrency_usesTheCurrencyScale(
      BigDecimal amount, String currency, String expected) {
    assertThat(ReceiptFormats.money(amount, Currency.getInstance(currency), Locale.US))
        .isEqualTo(expected);
  }

  @Test
  void money_negativeAmount_keepsTheSign() {
    assertThat(
            ReceiptFormats.money(new BigDecimal("-2.00"), Currency.getInstance("USD"), Locale.US))
        .isEqualTo("-$2.00");
  }

  @Test
  void money_moreDecimalsThanTheCurrency_isRefusedRatherThanRounded() {
    Currency usd = Currency.getInstance("USD");

    assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> ReceiptFormats.money(new BigDecimal("1.005"), usd, Locale.US));
  }

  @Test
  void time_andDate_useTheLocationZoneWithPlainSpaces() {
    Instant placed = Instant.parse("2026-10-14T01:27:00Z");
    ZoneId newYork = ZoneId.of("America/New_York");

    assertThat(ReceiptFormats.time(placed, newYork)).isEqualTo("9:27 PM");
    assertThat(ReceiptFormats.date(placed, newYork)).isEqualTo("Oct 13");
  }

  @ParameterizedTest
  @CsvSource({
    "+14847532984, (484) 753-2984",
    "+442079460958, 020 7946 0958",
    "not a phone, not a phone"
  })
  void phone_storedNumber_printsInNationalForm(String stored, String expected) {
    assertThat(ReceiptFormats.phone(stored)).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"James Doe, James D.", "' María  José García ', María G.", "Cher, Cher"})
  void shortName_name_keepsFirstNameAndLastInitial(String name, String expected) {
    assertThat(ReceiptFormats.shortName(name)).isEqualTo(expected);
  }

  @Test
  void moment_saysTheSameTimeInFourLengths() {
    Instant placed = Instant.parse("2026-10-14T01:27:00Z");

    assertThat(ReceiptFormats.moment(placed, ZoneId.of("America/New_York")))
        .containsExactly(
            "TUE, Oct 13, 9:27 PM", "TUE Oct 13 9:27PM", "Oct 13 9:27 PM", "Oct 13 9:27PM");
  }

  @Test
  void amount_leavesTheCurrencyOffAndNeverRounds() {
    Currency usd = Currency.getInstance("USD");

    assertThat(ReceiptFormats.amount(new BigDecimal("1234.5"), usd, Locale.US))
        .isEqualTo("1,234.50");
    assertThat(ReceiptFormats.amount(new BigDecimal("-5"), usd, Locale.US)).isEqualTo("-5.00");
    assertThatExceptionOfType(ArithmeticException.class)
        .isThrownBy(() -> ReceiptFormats.amount(new BigDecimal("1.005"), usd, Locale.US));
  }
}
