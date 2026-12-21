package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.MonthDay;
import org.junit.jupiter.api.Test;

/** A member's birthday: month and day only, and the time it was set moves only when it changes. */
class LoyaltyMemberTest {

  private static final Instant FIRST = Instant.parse("2026-12-01T10:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-05T10:00:00Z");

  @Test
  void setBirthday_keepsTheMonthAndDay_andMovesTheTimeOnlyWhenItChanges() {
    LoyaltyMember member = new LoyaltyMember();
    assertThat(member.getBirthday()).isEmpty();
    assertThat(member.getBirthdaySetAt()).isEmpty();

    assertThat(member.setBirthday(MonthDay.of(2, 29), FIRST)).isTrue();
    assertThat(member.setBirthday(MonthDay.of(2, 29), LATER)).isFalse();
    assertThat(member.getBirthday()).contains(MonthDay.of(2, 29));
    assertThat(member.getBirthdaySetAt()).contains(FIRST);

    assertThat(member.setBirthday(MonthDay.of(7, 14), LATER)).isTrue();
    assertThat(member.getBirthday()).contains(MonthDay.of(7, 14));
    assertThat(member.getBirthdaySetAt()).contains(LATER);
  }
}
