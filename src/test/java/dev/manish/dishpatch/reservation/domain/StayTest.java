package dev.manish.dishpatch.reservation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StayTest {

  private static final Instant SIX = Instant.parse("2027-03-12T18:00:00Z");

  @Test
  void peakWith_countsOnlyGuestsWhoArePresentTogether() {
    Stay party = stay(0, 120, 2);

    // The early and the late party both overlap this one, but one leaves as the other arrives.
    assertThat(party.peakWith(List.of(stay(-30, 60, 6), stay(30, 60, 5)))).isEqualTo(8);
    assertThat(party.peakWith(List.of(stay(-60, 61, 6), stay(0, 60, 5)))).isEqualTo(13);
    assertThat(party.peakWith(List.of(stay(30, 60, 4), stay(45, 60, 4)))).isEqualTo(10);
  }

  @Test
  void peakWith_ignoresPartiesThatLeftOrComeLater() {
    Stay party = stay(0, 90, 2);

    assertThat(party.peakWith(List.of())).isEqualTo(2);
    assertThat(party.peakWith(List.of(stay(-90, 90, 6), stay(90, 90, 6)))).isEqualTo(2);
  }

  @Test
  void stay_needsLengthAndGuests() {
    assertThatIllegalArgumentException().isThrownBy(() -> new Stay(SIX, SIX, 2));
    assertThatIllegalArgumentException().isThrownBy(() -> stay(0, 90, 0));
  }

  @Test
  void block_touchesStay_whenTheyShareAnyMoment() {
    ReservationBlock block =
        new ReservationBlock(UUID.randomUUID(), SIX, SIX.plusSeconds(3600), Optional.empty());

    assertThat(block.touches(stay(-90, 91, 2))).isTrue();
    assertThat(block.touches(stay(59, 90, 2))).isTrue();
    assertThat(block.touches(stay(-90, 90, 2))).isFalse();
    assertThat(block.touches(stay(60, 90, 2))).isFalse();
  }

  private static Stay stay(long fromMinutes, long minutes, int guests) {
    Instant from = SIX.plus(Duration.ofMinutes(fromMinutes));
    return new Stay(from, from.plus(Duration.ofMinutes(minutes)), guests);
  }
}
