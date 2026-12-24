package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LocationTest {

  @Test
  void new_storesTheSlugTrimmedInLowerCaseWithDefaults() {
    Location location = location(" Main-Street ");

    assertThat(location.getSlug()).isEqualTo("main-street");
    assertThat(location.getOrderingRules()).isEqualTo(OrderingRules.defaults());
    assertThat(location.getSettings()).isEqualTo(LocationSettings.defaults());
    assertThat(location.isAcceptingOrders()).isTrue();
    assertThat(location.getWeeklyHours()).isEmpty();
    assertThat(location.getDescription()).isEmpty();
    assertThat(location.getEmail()).isEmpty();
    assertThat(location.getTermsOfService()).isEmpty();
    assertThat(location.getPrivacyPolicy()).isEmpty();
    assertThat(location.getName()).isEqualTo("Main Street");
    assertThat(location.getPhone()).isEqualTo("+12125550123");
    assertThat(location.getOrderPrefix()).isEqualTo("MS-");
  }

  @Test
  void new_withoutTimeZone_isRefused() {
    assertThatThrownBy(() ->
            new Location(
                "main",
                "Main",
                address(),
                "+12125550123",
                null,
                Currency.getInstance("USD"),
                "MS-"))
        .isInstanceOf(NullPointerException.class)
        .hasMessage("timeZone");
  }

  @Test
  void locateAt_storesLongitudeFirstThenLatitude() {
    Location location = location("main");

    location.locateAt(40.7128, -74.006);

    assertThat(location.getPoint().orElseThrow().getX()).isEqualTo(-74.006);
    assertThat(location.getPoint().orElseThrow().getY()).isEqualTo(40.7128);
    assertThat(location.getPoint().orElseThrow().getSRID()).isEqualTo(4326);
  }

  @ParameterizedTest
  @CsvSource({"90.1,0", "-90.1,0", "0,180.1", "0,-180.1"})
  void locateAt_outOfRange_isRefused(double latitude, double longitude) {
    Location location = location("main");

    assertThatThrownBy(() -> location.locateAt(latitude, longitude))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void replaceWeeklyHours_sortsByDayThenOpenTime() {
    Location location = location("main");
    OpeningWindow evening =
        new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(17, 0), LocalTime.of(22, 0));
    OpeningWindow lunch =
        new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(11, 0), LocalTime.of(14, 0));
    OpeningWindow sunday =
        new OpeningWindow(DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(15, 0));

    location.replaceWeeklyHours(List.of(sunday, evening, lunch));

    assertThat(location.getWeeklyHours()).containsExactly(lunch, evening, sunday);
    OpeningWindow longerLunch =
        new OpeningWindow(DayOfWeek.MONDAY, LocalTime.of(11, 0), LocalTime.of(15, 0));
    location.replaceWeeklyHours(List.of(sunday, longerLunch));
    assertThat(location.getWeeklyHours()).containsExactly(longerLunch, sunday);
    assertThatIllegalArgumentException()
        .isThrownBy(() -> location.replaceWeeklyHours(List.of(lunch, longerLunch)));
    location.replaceWeeklyHours(List.of());
    assertThat(location.getWeeklyHours()).isEmpty();
  }

  @Test
  void describe_storesTheTextAndTheEmailInLowerCase() {
    Location location = location("main");
    String email = TestData.email();

    location.describe("Since 1999", " " + email.toUpperCase(Locale.ROOT) + " ");

    assertThat(location.getDescription()).contains("Since 1999");
    assertThat(location.getEmail()).contains(email);
    location.describe(null, null);
    assertThat(location.getDescription()).isEmpty();
    assertThat(location.getEmail()).isEmpty();
  }

  @Test
  void relocate_toAnotherAddress_clearsThePointUntilGeocoded() {
    Location location = location("main");
    location.locateAt(40.7, -74.0);
    PostalAddress moved = new PostalAddress("9 Elm St", null, "Boston", "MA", "02108", "US");

    location.relocate("Elm", address(), "+16175550123", ZoneId.of("America/New_York"));
    assertThat(location.getPoint()).isPresent();

    location.relocate("Elm", moved, "+16175550123", ZoneId.of("America/New_York"));
    assertThat(location.getPoint()).isEmpty();
    assertThat(location.getName()).isEqualTo("Elm");
    assertThat(location.getAddress()).isEqualTo(moved);
  }

  @Test
  void acceptOrders_false_pausesOrdering() {
    Location location = location("main");

    location.acceptOrders(false);

    assertThat(location.isAcceptingOrders()).isFalse();
  }

  @Test
  void changeLegalText_replacesBothTexts() {
    Location location = location("main");

    location.changeLegalText("Terms", "Privacy");

    assertThat(location.getTermsOfService()).contains("Terms");
    assertThat(location.getPrivacyPolicy()).contains("Privacy");
  }

  @Test
  void closeUntilAndReopen_setAndClearTheEarlyClosure() {
    Location location = location("main");
    Instant until = Instant.parse("2027-01-01T05:00:00Z");

    location.closeUntil(until);
    assertThat(location.getClosedUntil()).contains(until);

    location.reopen();
    assertThat(location.getClosedUntil()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "an ordinary evening,2024-01-08T20:00:00-05:00,2024-01-09T00:00:00-05:00",
    "just before midnight,2024-01-08T23:59:00-05:00,2024-01-09T00:00:00-05:00",
    "just after midnight,2024-01-09T00:01:00-05:00,2024-01-10T00:00:00-05:00",
    "the day clocks go forward,2027-03-14T01:30:00-05:00,2027-03-15T00:00:00-04:00",
    "the day clocks go back,2027-11-07T01:30:00-05:00,2027-11-08T00:00:00-05:00",
  })
  void closeForTheRestOfTheDay_endsAtTheLocationsNextMidnight(
      String name, String now, String expected) {
    Location location = location("main");

    Instant until = location.closeForTheRestOfTheDay(OffsetDateTime.parse(now).toInstant());

    assertThat(until).isEqualTo(OffsetDateTime.parse(expected).toInstant());
    assertThat(location.getClosedUntil()).contains(until);
  }

  @Test
  void changeImage_returnsTheReplacedPhotoToDelete() {
    Location location = location("photo");

    assertThat(location.changeImage("f/a", "https://img/a.png")).isEmpty();
    assertThat(location.getImageUrl()).contains("https://img/a.png");
    assertThat(location.changeImage("f/a", "https://img/a.png")).isEmpty();
    assertThat(location.changeImage("f/b", "https://img/b.png")).contains("f/a");
    assertThat(location.removeImage()).contains("f/b");
    assertThat(location.getImageUrl()).isEmpty();
    assertThat(location.removeImage()).isEmpty();
  }

  private static Location location(String slug) {
    return new Location(
        slug,
        "Main Street",
        address(),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        "MS-");
  }

  private static PostalAddress address() {
    return new PostalAddress("1 Main St", null, "New York", "NY", "10001", "us");
  }

  @Test
  void aNewCostOfAcceptance_clearsTheOwnersAcknowledgement_butTheSameOneKeepsIt() {
    Location location = location("main-street");
    LocalDate notice = LocalDate.of(2026, 12, 1);
    location.recordSurchargeNotice(notice, new BigDecimal("0.030"));
    location.acknowledgeSurchargeGap(UUID.randomUUID(), Instant.parse("2026-12-02T00:00:00Z"));

    location.recordSurchargeNotice(notice, new BigDecimal("0.03"));
    assertThat(location.getSurchargeSetup().acknowledgedAt()).isPresent();

    location.recordSurchargeNotice(notice, new BigDecimal("0.02"));
    assertThat(location.getSurchargeSetup().acknowledgedAt()).isEmpty();
    assertThat(location.getSurchargeSetup().acknowledgedBy()).isEmpty();
  }
}
