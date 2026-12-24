package dev.manish.dishpatch.location.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SpecialHoursFilterTest {

  private static final LocalDate FRIDAY = LocalDate.parse("2027-03-12");
  private static final Instant FIVE = Instant.parse("2027-03-12T23:00:00Z");
  private static final Instant EIGHT = Instant.parse("2027-03-13T02:00:00Z");
  private static final Instant HALF_PAST_MIDNIGHT = Instant.parse("2027-03-13T06:30:00Z");
  private static final List<Instant> TIMES = List.of(FIVE, EIGHT, HALF_PAST_MIDNIGHT);

  private final UUID id = UUID.randomUUID();
  private final Location location = mock(Location.class);
  private final LocationRepository locations = mock(LocationRepository.class);
  private final SpecialHoursRepository specialHours = mock(SpecialHoursRepository.class);
  private final SpecialHoursFilter filter = new SpecialHoursFilter(locations, specialHours);

  @BeforeEach
  void locationIsInChicago_withoutSpecialHours() {
    when(location.getTimeZone()).thenReturn(ZoneId.of("America/Chicago"));
    when(location.getClosedUntil()).thenReturn(Optional.empty());
    when(locations.findById(id)).thenReturn(Optional.of(location));
    when(specialHours.findByLocationIdAndDateBetweenOrderByDate(id, FRIDAY, FRIDAY))
        .thenReturn(List.of());
  }

  @Test
  void ordinaryDate_keepsEveryTime() {
    assertThat(filter.keepOpen(id, FRIDAY, TIMES)).isEqualTo(TIMES);
  }

  @Test
  void holidayClosure_keepsNone() {
    special(SpecialHours.closed(id, FRIDAY, "Holiday"));

    assertThat(filter.keepOpen(id, FRIDAY, TIMES)).isEmpty();
  }

  @Test
  void oneOffHours_keepTheTimesInsideThem_pastMidnightToo() {
    special(SpecialHours.open(id, FRIDAY, LocalTime.of(19, 0), LocalTime.of(1, 0), null));

    assertThat(filter.keepOpen(id, FRIDAY, TIMES)).containsExactly(EIGHT, HALF_PAST_MIDNIGHT);
  }

  @Test
  void earlyClosure_dropsTheTimesBeforeItEnds() {
    when(location.getClosedUntil()).thenReturn(Optional.of(EIGHT));

    assertThat(filter.keepOpen(id, FRIDAY, TIMES)).containsExactly(EIGHT, HALF_PAST_MIDNIGHT);
  }

  @Test
  void unknownLocation_isNotFound() {
    when(locations.findById(any())).thenReturn(Optional.empty());

    assertThatThrownBy(() -> filter.keepOpen(id, FRIDAY, TIMES))
        .isInstanceOf(DomainException.class);
  }

  private void special(SpecialHours hours) {
    when(specialHours.findByLocationIdAndDateBetweenOrderByDate(id, FRIDAY, FRIDAY))
        .thenReturn(List.of(hours));
  }
}
