package dev.manish.dishpatch.reservation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReservationStatusTest {

  @ParameterizedTest
  @CsvSource({
    "BOOKED, SEATED;NO_SHOW;CANCELLED",
    "SEATED, BOOKED;COMPLETED",
    "NO_SHOW, BOOKED;SEATED",
    "COMPLETED, SEATED",
    "CANCELLED, ''",
  })
  void canBecome_allowsEachStep_andTakingItBack_butNotCancellation(
      ReservationStatus from, String allowed) {
    EnumSet<ReservationStatus> next = EnumSet.noneOf(ReservationStatus.class);
    Arrays.stream(ReservationStatus.values()).filter(from::canBecome).forEach(next::add);

    assertThat(next)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(allowed.split(";"))
                .filter(name -> !name.isEmpty())
                .map(ReservationStatus::valueOf)
                .toList());
  }

  @Test
  void seats_areHeldOnlyWhileThePartyIsExpectedOrSeated() {
    assertThat(ReservationStatus.HOLDING_SEATS)
        .containsExactlyInAnyOrder(ReservationStatus.BOOKED, ReservationStatus.SEATED);
  }

  @Test
  void become_refusesStepsThatAreNotAllowed() {
    Instant now = Instant.now();
    Reservation reservation =
        new Reservation(
            UUID.randomUUID(),
            Optional.empty(),
            new Stay(now, now.plusSeconds(60), 2),
            new Guest("Ana", Optional.empty(), "+12175550123", ""));

    assertThatIllegalStateException()
        .isThrownBy(() -> reservation.become(ReservationStatus.COMPLETED));
  }
}
