package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of how a member's tier is worked out. */
class TierTest {

  private static final Instant NOW = Instant.parse("2027-03-17T16:00:00Z");
  private static final Tier SILVER = tier("Silver", 0, true);
  private static final Tier GOLD = tier("Gold", 500, true);
  private static final Tier RETIRED = tier("Retired", 800, false);
  private static final Tier PLATINUM = tier("Platinum", 1000, true);
  private static final List<Tier> TIERS = List.of(PLATINUM, SILVER, RETIRED, GOLD);

  @ParameterizedTest(name = "{0} qualifying points reach {1}, next {2}")
  @CsvSource(
      textBlock =
          """
          # qualifying points, reached (blank: none), next (blank: none)
          -20,  Silver,   Gold
          0,    Silver,   Gold
          499,  Silver,   Gold
          500,  Gold,     Platinum
          900,  Gold,     Platinum
          1000, Platinum,
          5000, Platinum,
          """)
  void reachedWithAndNextAfter_skipInactiveTiers(int points, String reached, String next) {
    assertThat(Tier.reachedWith(TIERS, points).map(Tier::name))
        .isEqualTo(Optional.ofNullable(reached));
    assertThat(Tier.nextAfter(TIERS, points).map(Tier::name)).isEqualTo(Optional.ofNullable(next));
  }

  @ParameterizedTest(name = "reached {0}, override {1} until {2} -> {3}")
  @CsvSource(
      textBlock =
          """
          # reached (blank: none), override (blank: none), override ends in minutes (blank: never),
          # tier in force (blank: none)
          Gold,   ,         ,    Gold
          Gold,   Platinum, ,    Platinum
          Gold,   Platinum, 60,  Platinum
          Gold,   Platinum, 0,   Gold
          Gold,   Platinum, -60, Gold
          Gold,   Retired,  ,    Gold
          ,       Retired,  ,
          ,       Silver,   ,    Silver
          """)
  void inForce_letsLastingActiveOverridesWin_andFallsBackToTheReachedTier(
      String reached, String override, Long endsIn, String inForce) {
    Optional<Tier> tier =
        Tier.inForce(
            byName(reached),
            byName(override),
            endsIn == null ? null : NOW.plusSeconds(endsIn * 60),
            NOW);

    assertThat(tier.map(Tier::name)).isEqualTo(Optional.ofNullable(inForce));
  }

  @ParameterizedTest(name = "minimum {0}, member {1}, tiers {2} -> {3}")
  @CsvSource(
      textBlock =
          """
          # minimum (blank: none), member tier (blank: none), tiers on, meets
          ,        ,         true,  true
          Gold,    Gold,     true,  true
          Gold,    Platinum, true,  true
          Gold,    Silver,   true,  false
          Gold,    ,         true,  false
          Gold,    ,         false, true
          Retired, ,         true,  false
          Retired, Platinum, true,  false
          Retired, ,         false, true
          """)
  void meets_failsClosedForAnUnavailableMinimum(
      String minimum, String member, boolean tiersEnabled, boolean meets) {
    assertThat(Tier.meets(byName(minimum).orElse(null), byName(member), tiersEnabled))
        .isEqualTo(meets);
  }

  @ParameterizedTest(name = "{0} points with multiplier {1} is refused")
  @CsvSource({"-1, 1", "0, 0.99"})
  void create_refusesNegativeThresholdsAndMultipliersUnderOne(
      int minPoints, BigDecimal multiplier) {
    assertThatThrownBy(() -> new Tier(UUID.randomUUID(), "Bad", minPoints, multiplier, true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Optional<Tier> byName(String name) {
    return TIERS.stream().filter(tier -> tier.name().equals(name)).findFirst();
  }

  private static Tier tier(String name, int minPoints, boolean active) {
    return new Tier(UUID.randomUUID(), name, minPoints, new BigDecimal("1.25"), active);
  }
}
