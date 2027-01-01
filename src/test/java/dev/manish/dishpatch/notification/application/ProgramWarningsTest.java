package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.identity.OwnerContacts;
import dev.manish.dishpatch.identity.PairedPrograms;
import dev.manish.dishpatch.identity.PairedPrograms.PairedProgram;
import dev.manish.dishpatch.identity.PairedPrograms.Problem;
import dev.manish.dishpatch.location.LocationHours;
import dev.manish.dishpatch.shared.security.DeviceKind;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** When a program that stopped is worth a warning, and when an email (KAN-440). */
class ProgramWarningsTest {

  private static final Instant NOW = Instant.parse("2026-12-26T17:00:00Z");

  private final UUID locationId = UUID.randomUUID();
  private final UUID programId = UUID.randomUUID();
  private final PairedPrograms programs = mock(PairedPrograms.class);
  private final LocationHours hours = mock(LocationHours.class);
  private final OwnerContacts owners = mock(OwnerContacts.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final ProgramWarnings warnings =
      new ProgramWarnings(programs, hours, owners, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void open() {
    when(hours.openSince(locationId, NOW)).thenReturn(Optional.of(minutesAgo(120)));
    when(owners.activeOwnerIds()).thenReturn(List.of(UUID.randomUUID()));
  }

  @ParameterizedTest
  @CsvSource({
    "4, , 120, false", // quiet, but not for long
    "6, , 120, true",
    "600, , 3, false", // the computer was off at night and may still start
    "600, , 6, true",
    "1, 4, 120, false", // in trouble, but not for long
    "1, 6, 120, true",
  })
  void program_isWarnedOf_onlyOnceItHasStoppedForFiveMinutesOfOpeningHours(
      int heard, @Nullable Integer trouble, int opened, boolean warned) {
    when(hours.openSince(locationId, NOW)).thenReturn(Optional.of(minutesAgo(opened)));
    when(programs.all()).thenReturn(List.of(program(heard, trouble, null)));

    assertThat(warnings.at(locationId)).hasSize(warned ? 1 : 0);
    assertThat(warnings.at(UUID.randomUUID())).isEmpty();
  }

  @Test
  void closedLocation_isWarnedOfNothing() {
    when(hours.openSince(locationId, NOW)).thenReturn(Optional.empty());
    when(programs.all()).thenReturn(List.of(program(600, null, null)));

    assertThat(warnings.at(locationId)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "10, , true", // nobody was told yet
    "100, 90, false", // told of this stop
    "10, 50, false", // told of the stop before, less than an hour ago
    "10, 70, true",
  })
  void owners_areToldOnceForEachStop_andNotMoreThanOnceAnHour(
      int heard, @Nullable Integer told, boolean mailed) {
    when(programs.all()).thenReturn(List.of(program(heard, null, told)));

    try (var scope = TenantContext.open(UUID.randomUUID())) {
      warnings.tellOwners(scheduler);
    }

    verify(scheduler, mailed ? times(1) : never()).scheduleIfNotExists(any());
    verify(programs, mailed ? times(1) : never()).warned(programId, NOW);
  }

  private PairedProgram program(int heard, @Nullable Integer trouble, @Nullable Integer told) {
    return new PairedProgram(
        programId,
        locationId,
        "Old till link",
        DeviceKind.TILL_LINK,
        minutesAgo(heard),
        Optional.ofNullable(trouble).map(ago -> new Problem("No till", minutesAgo(ago))),
        Optional.ofNullable(told).map(ProgramWarningsTest::minutesAgo));
  }

  private static Instant minutesAgo(int minutes) {
    return NOW.minusSeconds(60L * minutes);
  }
}
