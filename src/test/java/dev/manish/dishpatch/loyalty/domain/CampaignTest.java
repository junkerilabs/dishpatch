package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of a campaign's status and of when it applies to an order. */
class CampaignTest {

  private static final Instant NOW = Instant.parse("2027-03-17T16:00:00Z");
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
  private static final UUID LOCATION = UUID.randomUUID();

  @ParameterizedTest(name = "archived {0}, active {1}, starts {2}, ends {3} -> {4}")
  @CsvSource(
      textBlock =
          """
          # archived, active, starts (minutes from now), ends (minutes from now), status
          true,  true,  ,    ,   ARCHIVED
          true,  false, ,   -1,  ARCHIVED
          false, true,  ,    0,  ENDED
          false, false, -60, -1, ENDED
          false, false, ,    ,   PAUSED
          false, false, 60,  ,   PAUSED
          false, true,  1,   ,   SCHEDULED
          false, true,  0,   1,  ACTIVE
          false, true,  ,    ,   ACTIVE
          """)
  void status_isCheckedArchivedEndedPausedScheduledActive(
      boolean archived, boolean active, Long startsIn, Long endsIn, Campaign.Status status) {
    Campaign campaign =
        new Campaign(
            UUID.randomUUID(),
            "Double days",
            Campaign.Type.MULTIPLIER,
            new BigDecimal("2"),
            null,
            Set.of(),
            Set.of(),
            Set.of(),
            startsIn == null ? null : NOW.plusSeconds(startsIn * 60),
            endsIn == null ? null : NOW.plusSeconds(endsIn * 60),
            null,
            active,
            archived);

    assertThat(campaign.status(NOW)).isEqualTo(status);
  }

  @ParameterizedTest(name = "{0} at {1}, here {2}, min tier {3}, member {4}, tiers {5} -> {6}")
  @CsvSource(
      textBlock =
          """
          # type, placed at (UTC), days (blank: every day), at its location, min tier points
          # (blank: none; -1: inactive), member tier points (blank: none), tiers on, applies
          MULTIPLIER,  2027-03-17T16:00:00Z, ,                 true,  ,    ,    true,  true
          MULTIPLIER,  2027-03-17T16:00:00Z, WEDNESDAY,        true,  ,    ,    true,  true
          MULTIPLIER,  2027-03-17T16:00:00Z, MONDAY|TUESDAY,   true,  ,    ,    true,  false
          MULTIPLIER,  2027-03-18T02:00:00Z, WEDNESDAY,        true,  ,    ,    true,  true
          MULTIPLIER,  2027-03-18T02:00:00Z, THURSDAY,         true,  ,    ,    true,  false
          MULTIPLIER,  2027-03-17T16:00:00Z, ,                 false, ,    ,    true,  false
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  500, 500, true,  true
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  500, 1000,true,  true
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  500, 100, true,  false
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  500, ,    true,  false
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  500, ,    false, true
          ITEM_BONUS,  2027-03-17T16:00:00Z, ,                 true,  -1,  ,    true,  false
          FIRST_ORDER, 2027-03-17T16:00:00Z, ,                 true,  ,    ,    true,  true
          BIRTHDAY,    2027-03-17T16:00:00Z, ,                 true,  ,    ,    true,  false
          """)
  void appliesTo_readsTheDayInTheLocationsZoneAndChecksPlaceAndTier(
      Campaign.Type type,
      Instant placedAt,
      String days,
      boolean atItsLocation,
      Integer minTierPoints,
      Integer memberTierPoints,
      boolean tiersEnabled,
      boolean applies) {
    Tier minTier =
        minTierPoints == null
            ? null
            : new Tier(
                UUID.randomUUID(),
                "Gold",
                Math.abs(minTierPoints),
                BigDecimal.ONE,
                minTierPoints >= 0);
    Campaign campaign =
        new Campaign(
            UUID.randomUUID(),
            "Campaign",
            type,
            type == Campaign.Type.MULTIPLIER ? new BigDecimal("1.5") : null,
            type == Campaign.Type.MULTIPLIER ? null : 10,
            Set.of(),
            Set.of(atItsLocation ? LOCATION : UUID.randomUUID()),
            days(days),
            null,
            null,
            minTier,
            true,
            false);
    Optional<Tier> memberTier =
        Optional.ofNullable(memberTierPoints)
            .map(points -> new Tier(UUID.randomUUID(), "Member", points, BigDecimal.ONE, true));
    OrderSnapshot order =
        new OrderSnapshot(
            LOCATION,
            NEW_YORK,
            placedAt,
            EarnRulesTest.usd("10.00"),
            EarnRulesTest.usd("0.00"),
            List.of());

    assertThat(campaign.appliesTo(order, memberTier, tiersEnabled)).isEqualTo(applies);
  }

  @ParameterizedTest(name = "{0} with multiplier {1} and bonus {2} is refused")
  @CsvSource(
      textBlock =
          """
          MULTIPLIER,  ,    10
          MULTIPLIER,  1,
          MULTIPLIER,  2,   10
          ITEM_BONUS,  ,
          ITEM_BONUS,  ,     0
          FIRST_ORDER, 2,   10
          BIRTHDAY,    ,    -5
          """)
  void create_refusesTermsThatDoNotFitTheType(
      Campaign.Type type, BigDecimal multiplier, Integer bonus) {
    assertThatThrownBy(() ->
            new Campaign(
                UUID.randomUUID(),
                "Bad",
                type,
                multiplier,
                bonus,
                Set.of(),
                Set.of(),
                Set.of(),
                null,
                null,
                null,
                true,
                false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Set<DayOfWeek> days(String days) {
    return days == null
        ? Set.of()
        : Arrays.stream(days.split("\\|")).map(DayOfWeek::valueOf).collect(Collectors.toSet());
  }
}
