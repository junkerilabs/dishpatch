package dev.manish.dishpatch.reservation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReservationSettingsTest {

  private static final SeatingHours FRIDAY_LUNCH = hours(DayOfWeek.FRIDAY, 12, 14);
  private static final SeatingHours FRIDAY_DINNER = hours(DayOfWeek.FRIDAY, 17, 21);
  private static final SeatingHours MONDAY_DINNER = hours(DayOfWeek.MONDAY, 17, 21);

  @Test
  void newSettings_areOff_withNoHours() {
    ReservationSettings settings = new ReservationSettings(UUID.randomUUID());

    assertThat(settings.getRules()).isEqualTo(BookingRules.DEFAULT);
    assertThat(settings.getRules().enabled()).isFalse();
    assertThat(settings.getHours()).isEmpty();
  }

  @Test
  void change_replacesTheWeek_andListsItInOrder() {
    ReservationSettings settings = new ReservationSettings(UUID.randomUUID());
    BookingRules open = new BookingRules(true, 15, 120, 2, 10, 60, 120, 30);

    settings.change(open, List.of(FRIDAY_DINNER, FRIDAY_LUNCH), true);
    settings.change(open, List.of(FRIDAY_DINNER, MONDAY_DINNER, FRIDAY_DINNER), true);

    assertThat(settings.getRules()).isEqualTo(open);
    assertThat(settings.getHours()).containsExactly(MONDAY_DINNER, FRIDAY_DINNER);
  }

  @Test
  void block_mustEndAfterItStarts() {
    Instant start = Instant.parse("2027-01-01T17:00:00Z");
    UUID location = UUID.randomUUID();

    assertThatThrownBy(() -> new ReservationBlock(location, start, start, Optional.empty()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(
            new ReservationBlock(location, start, start.plusSeconds(60), Optional.empty())
                .getReason())
        .isEmpty();
  }

  private static SeatingHours hours(DayOfWeek day, int first, int last) {
    return new SeatingHours(day, LocalTime.of(first, 0), LocalTime.of(last, 0));
  }
}
