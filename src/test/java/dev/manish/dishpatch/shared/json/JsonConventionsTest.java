package dev.manish.dishpatch.shared.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.context.annotation.Import;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Pins every JSON convention from ADR 0012 against the mapper the application uses. */
@JsonTest
@Import(JsonConfiguration.class)
class JsonConventionsTest {

  private static final Instant PLACED_AT = Instant.parse("2026-12-18T14:05:00Z");

  @Autowired private JsonMapper mapper;

  enum OrderStatus {
    READY_FOR_PICKUP
  }

  record OrderView(
      String customerName,
      Money total,
      BigDecimal taxRate,
      Instant placedAt,
      LocalDate businessDate,
      LocalTime opensAt,
      ZoneId timeZone,
      OrderStatus status,
      String note) {}

  record StatusRequest(OrderStatus status) {}

  record PlacedAtRequest(Instant placedAt) {}

  record TotalRequest(Money total) {}

  @Test
  void write_order_usesCamelCaseAndOmitsNulls() {
    String json = mapper.writeValueAsString(order(PLACED_AT));

    assertThat(json)
        .contains("\"customerName\":\"Ada\"")
        .doesNotContain("note")
        .doesNotContain("null");
  }

  @Test
  void write_money_isAmountStringAtCurrencyScaleWithCurrencyCode() {
    String json = mapper.writeValueAsString(Money.of("12.5", "USD"));

    assertThat(json).isEqualTo("{\"amount\":\"12.50\",\"currency\":\"USD\"}");
  }

  @Test
  void write_decimal_isPlainStringNeverNumberOrExponent() {
    assertThat(mapper.writeValueAsString(new BigDecimal("0.0825"))).isEqualTo("\"0.0825\"");
    assertThat(mapper.writeValueAsString(new BigDecimal("1E+3"))).isEqualTo("\"1000\"");
  }

  @Test
  void write_instant_isUtcWithExactlyThreeFractionDigits() {
    assertThat(mapper.writeValueAsString(PLACED_AT)).isEqualTo("\"2026-12-18T14:05:00.000Z\"");
    assertThat(mapper.writeValueAsString(Instant.parse("2026-12-18T14:05:00.123456789Z")))
        .isEqualTo("\"2026-12-18T14:05:00.123Z\"");
  }

  @Test
  void write_localValuesAndZone_areIsoLocalValuesWithSeparateTimeZone() {
    String json = mapper.writeValueAsString(order(PLACED_AT));

    assertThat(json)
        .contains("\"businessDate\":\"2026-12-18\"")
        .contains("\"opensAt\":\"09:30:00\"")
        .contains("\"timeZone\":\"America/New_York\"");
  }

  @Test
  void write_enum_isUpperSnakeCaseName() {
    assertThat(mapper.writeValueAsString(order(PLACED_AT)))
        .contains("\"status\":\"READY_FOR_PICKUP\"");
  }

  @Test
  void read_unknownProperty_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() ->
            mapper.readValue(
                "{\"status\":\"READY_FOR_PICKUP\",\"stauts\":\"x\"}", StatusRequest.class))
        .withMessageContaining("stauts");
  }

  @Test
  void read_enumAsNumber_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() -> mapper.readValue("{\"status\":0}", StatusRequest.class));
  }

  @Test
  void read_unknownEnumValue_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() -> mapper.readValue("{\"status\":\"LOST\"}", StatusRequest.class));
  }

  @Test
  void read_instantWithOffset_isConvertedToUtc() {
    PlacedAtRequest request =
        mapper.readValue("{\"placedAt\":\"2026-12-18T09:05:00-05:00\"}", PlacedAtRequest.class);

    assertThat(request.placedAt()).isEqualTo(PLACED_AT);
  }

  @Test
  void read_money_acceptsStringAmountAndSetsScale() {
    TotalRequest request =
        mapper.readValue(
            "{\"total\":{\"amount\":\"12.5\",\"currency\":\"USD\"}}", TotalRequest.class);

    assertThat(request.total()).isEqualTo(Money.of("12.50", "USD"));
  }

  @Test
  void read_moneyWithNumericAmount_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() ->
            mapper.readValue(
                "{\"total\":{\"amount\":12.5,\"currency\":\"USD\"}}", TotalRequest.class));
  }

  @Test
  void read_decimalAsNumber_isRejectedWithTheReason() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() -> mapper.readValue("0.0825", BigDecimal.class))
        .withMessageContaining("a decimal is written as a string");
  }

  @Test
  void read_moneyWithNonNumericAmountString_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() ->
            mapper.readValue(
                "{\"total\":{\"amount\":\"twelve\",\"currency\":\"USD\"}}", TotalRequest.class))
        .withMessageContaining("not a decimal number");
  }

  @Test
  void read_moneyWithTooManyDecimals_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(() ->
            mapper.readValue(
                "{\"total\":{\"amount\":\"12.505\",\"currency\":\"USD\"}}", TotalRequest.class));
  }

  @Test
  void read_trailingContent_isRejected() {
    assertThatExceptionOfType(JacksonException.class)
        .isThrownBy(
            () -> mapper.readValue("{\"status\":\"READY_FOR_PICKUP\"} {}", StatusRequest.class));
  }

  private static OrderView order(Instant placedAt) {
    return new OrderView(
        "Ada",
        Money.of("12.50", "USD"),
        new BigDecimal("0.0825"),
        placedAt,
        LocalDate.of(2026, 12, 18),
        LocalTime.of(9, 30),
        ZoneId.of("America/New_York"),
        OrderStatus.READY_FOR_PICKUP,
        null);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1E+3",
        "1e3",
        "1E+500000000",
        "1E-500000000",
        "0.00000000000000000000000000000000000000001"
      })
  void read_decimalWithAnExponentOrTooLong_isRejectedBeforeAnyArithmetic(String amount) {
    String body = "{\"total\":{\"amount\":\"%s\",\"currency\":\"USD\"}}".formatted(amount);

    assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () ->
            assertThatExceptionOfType(JacksonException.class)
                .isThrownBy(() -> mapper.readValue(body, TotalRequest.class))
                .withMessageContaining("written in full"));
  }
}
