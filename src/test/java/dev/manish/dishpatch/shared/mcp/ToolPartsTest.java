package dev.manish.dishpatch.shared.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The money, times, periods and cursors that every tool writes in the same way (KAN-397). */
class ToolPartsTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final LocalDate DAY_CLOCKS_CHANGE = LocalDate.of(2026, 3, 8);

  @Test
  void money_hasItsCurrencyAndDecimalPlaces() {
    assertThat(ToolText.money(Money.of("12.5", "USD"))).isEqualTo("12.50 USD");
    assertThat(ToolText.money(BigDecimal.ZERO, Currency.getInstance("USD"))).isEqualTo("0.00 USD");
    assertThat(ToolText.money(new BigDecimal("1200"), Currency.getInstance("JPY")))
        .isEqualTo("1200 JPY");
  }

  @Test
  void time_isOnThePlacesClock() {
    assertThat(ToolText.time(Instant.parse("2026-12-30T00:05:59Z"), CHICAGO))
        .isEqualTo("2026-12-29T18:05:00-06:00");
  }

  @Test
  void period_isWholeLocalDays_alsoWhenTheClocksChange() {
    ToolPeriod day = ToolPeriod.of(DAY_CLOCKS_CHANGE, DAY_CLOCKS_CHANGE, List.of(CHICAGO));

    assertThat(day.start()).contains(Instant.parse("2026-03-08T06:00:00Z"));
    assertThat(day.end()).contains(Instant.parse("2026-03-09T05:00:00Z"));
    assertThat(day.text()).isEqualTo("2026-03-08");
    assertThat(ToolPeriod.of(DAY_CLOCKS_CHANGE, null, List.of(CHICAGO)))
        .returns(true, period -> period.end().isEmpty())
        .returns("since 2026-03-08", ToolPeriod::text);
    assertThat(ToolPeriod.of(null, DAY_CLOCKS_CHANGE, List.of(CHICAGO)).text())
        .isEqualTo("up to 2026-03-08");
    assertThat(ToolPeriod.of(null, null, List.of(CHICAGO, ZoneId.of("UTC"))).text())
        .isEqualTo("everything on record");
  }

  @Test
  void period_thatMeansDifferentHours_orEndsFirst_isRefused() {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(
            () -> ToolPeriod.of(DAY_CLOCKS_CHANGE, null, List.of(CHICAGO, ZoneId.of("UTC"))));
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() ->
            ToolPeriod.of(DAY_CLOCKS_CHANGE, DAY_CLOCKS_CHANGE.minusDays(1), List.of(CHICAGO)));
  }

  @Test
  void cursor_isReadByWhoeverGotIt_andNobodyElse() {
    StaffMember owner = StaffMember.owner(UUID.randomUUID());
    TimeIdCursor end = new TimeIdCursor(Instant.parse("2026-03-14T17:00:00Z"), UUID.randomUUID());
    String cursor = ToolCursor.write(end, owner);

    assertThat(ToolCursor.read(cursor, owner)).contains(end);
    assertRefused(cursor, StaffMember.owner(UUID.randomUUID()));
    assertRefused("%sx".formatted(cursor), owner);
    assertRefused(end.encode(), owner);
  }

  private static void assertRefused(String cursor, StaffMember person) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> ToolCursor.read(cursor, person));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void noCursor_isTheFirstPage(String cursor) {
    assertThat(ToolCursor.read(cursor, StaffMember.owner(UUID.randomUUID()))).isEmpty();
  }
}
