package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** How many points one manual adjustment may move, by the role making it. */
class AdjustmentLimitTest {

  @ParameterizedTest(name = "{0} adjusting {1} points: {2}")
  @CsvSource(
      textBlock =
          """
          # limit, points, allowed
          MANAGER, 500,         true
          MANAGER, -500,        true
          MANAGER, 1,           true
          MANAGER, 501,         false
          MANAGER, -501,        false
          MANAGER, 0,           false
          OWNER,   1000000,     true
          OWNER,   -1000000,    true
          OWNER,   1000001,     false
          OWNER,   -2147483648, false
          OWNER,   0,           false
          """)
  void allows_pointsWithinTheRolesLimitEitherWay(
      AdjustmentLimit limit, int points, boolean allowed) {
    assertThat(limit.allows(points)).isEqualTo(allowed);
  }

  @ParameterizedTest(name = "{0} may move {1} points")
  @CsvSource({"MANAGER, 500", "OWNER, 1000000"})
  void points_isTheLimit(AdjustmentLimit limit, int points) {
    assertThat(limit.points()).isEqualTo(points);
    assertThat(AdjustmentLimit.MANAGER_POINTS).isEqualTo(AdjustmentLimit.MANAGER.points());
  }

  @ParameterizedTest(name = "{0} adjustments in a day alert: {1}")
  @CsvSource({"0, false", "1, false", "9, false", "10, true", "11, false", "20, true"})
  void alertsAt_everyTenthAdjustment_butNeverAtNone(long adjustments, boolean alerts) {
    assertThat(AdjustmentLimit.alertsAt(adjustments)).isEqualTo(alerts);
  }
}
