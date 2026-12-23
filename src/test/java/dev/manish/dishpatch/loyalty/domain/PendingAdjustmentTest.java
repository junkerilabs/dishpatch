package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PendingAdjustmentTest {

  private static final Instant NOW = Instant.parse("2027-01-05T10:00:00Z");

  @Test
  void request_waitsUntilAnOwnerApprovesOnce_withTheRowItPosted() {
    UUID owner = UUID.randomUUID();
    UUID entry = UUID.randomUUID();
    PendingAdjustment request = request(600);

    request.approve(owner, entry, NOW);

    assertThat(request.getStatus()).isEqualTo(PendingAdjustment.Status.APPROVED);
    assertThat(request.getDecidedBy()).contains(owner);
    assertThat(request.getDecidedAt()).contains(NOW);
    assertThat(request.getEntryId()).contains(entry);
    assertThatThrownBy(() -> request.decline(owner, NOW)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void decline_postsNothing_andCannotBeApprovedAfter() {
    PendingAdjustment request = request(-700);

    request.decline(UUID.randomUUID(), NOW);

    assertThat(request.getStatus()).isEqualTo(PendingAdjustment.Status.DECLINED);
    assertThat(request.getEntryId()).isEmpty();
    assertThatThrownBy(() -> request.approve(UUID.randomUUID(), UUID.randomUUID(), NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void expire_needsNoOwner_andEndsTheRequest() {
    PendingAdjustment request = request(600);

    request.expire(NOW);

    assertThat(request.getStatus()).isEqualTo(PendingAdjustment.Status.EXPIRED);
    assertThat(request.getDecidedBy()).isEmpty();
    assertThat(request.getDecidedAt()).contains(NOW);
    assertThatThrownBy(() -> request.approve(UUID.randomUUID(), UUID.randomUUID(), NOW))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void request_ofZeroPoints_isRefused() {
    assertThatThrownBy(() -> request(0)).isInstanceOf(IllegalArgumentException.class);
  }

  private static PendingAdjustment request(int points) {
    return PendingAdjustment.request(
        UUID.randomUUID(),
        points,
        "Sorry",
        null,
        UUID.randomUUID(),
        PendingAdjustment.Why.OVER_ONE_ADJUSTMENT);
  }
}
