package dev.manish.dishpatch.timeclock.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.timeclock.domain.TimeEntry.Problem;
import dev.manish.dishpatch.timeclock.domain.TimeEntry.State;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TimeEntryTest {

  private static final Instant NINE = Instant.parse("2026-12-30T14:00:00Z");

  @Test
  void shift_goesFromClockingInOverOneBreakToClockingOut() {
    TimeEntry entry = begun();
    assertThat(entry.state(after(1))).isEqualTo(State.WORKING);

    entry.startBreak(false, after(3));
    assertThat(entry.isOnBreak()).isTrue();
    assertThat(entry.endBreak(after(4))).isTrue();
    assertThat(entry.endBreak(after(4))).isFalse();
    entry.clockOut(after(8));

    assertThat(entry.state(after(9))).isEqualTo(State.FINISHED);
    assertThat(entry.problems(after(9))).isEmpty();
    assertThat(entry.getTimes().worked(after(9))).isEqualTo(Duration.ofHours(7));
  }

  @Test
  void clockOut_endsTheBreakThatIsOn() {
    TimeEntry entry = begun();
    entry.startBreak(false, after(6));

    entry.clockOut(after(8));

    assertThat(entry.isOnBreak()).isFalse();
    assertThat(entry.getTimes().worked(after(9))).isEqualTo(Duration.ofHours(6));
  }

  @Test
  void forgottenClockOut_isShown_andNothingIsFilledIn() {
    TimeEntry entry = begun();

    assertThat(entry.problems(after(15))).isEmpty();
    assertThat(entry.state(after(16))).isEqualTo(State.NO_CLOCK_OUT);
    assertThat(entry.problems(after(16))).containsExactly(Problem.NO_CLOCK_OUT);
    assertThat(entry.getClockedOutAt()).isEmpty();

    TimeEntry followed = begun();
    followed.leaveOpen();
    assertThat(followed.state(after(1))).isEqualTo(State.NO_CLOCK_OUT);
  }

  @Test
  void problems_nameWhatManagersShouldLookAt_untilCorrected() {
    TimeEntry endOnly =
        new TimeEntry(
            UUID.randomUUID(), UUID.randomUUID(), "Ana", new ShiftTimes(null, NINE, List.of()));
    assertThat(endOnly.problems(after(1))).containsExactly(Problem.NO_CLOCK_IN);
    TimeEntry tooLong = begun();
    tooLong.clockOut(after(20));
    tooLong.noteUnmatchedPunch();
    assertThat(tooLong.problems(after(21)))
        .containsExactlyInAnyOrder(Problem.LONG_SHIFT, Problem.UNMATCHED_PUNCH);

    tooLong.correct(new ShiftTimes(NINE, after(8), List.of()));
    assertThat(tooLong.problems(after(21))).isEmpty();
    tooLong.noteUnmatchedPunch();
    tooLong.remove(after(22));
    assertThat(tooLong.problems(after(22))).isEmpty();
    assertThat(tooLong.state(after(22))).isEqualTo(State.REMOVED);
  }

  private static TimeEntry begun() {
    return new TimeEntry(
        UUID.randomUUID(), UUID.randomUUID(), "Ana", new ShiftTimes(NINE, null, List.of()));
  }

  private static Instant after(long hours) {
    return NINE.plus(Duration.ofHours(hours));
  }
}
