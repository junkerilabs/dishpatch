package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** An OAuth state works once, for its own location and owner, before it expires (KAN-220). */
class ConnectStateTest {

  private static final Instant NOON = Instant.parse("2026-12-21T12:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final UUID owner = UUID.randomUUID();
  private final ConnectState state =
      new ConnectState(location, owner, "a".repeat(64), NOON.plusSeconds(900));

  @Test
  void use_worksOnce() {
    assertThat(state.use(location, owner, NOON)).isTrue();
    assertThat(state.use(location, owner, NOON)).isFalse();
  }

  @Test
  void use_byAnotherOwnerOrForAnotherLocation_failsAndUsesItUp() {
    assertThat(state.use(location, UUID.randomUUID(), NOON)).isFalse();
    assertThat(state.use(location, owner, NOON)).isFalse();

    ConnectState other = new ConnectState(location, owner, "b".repeat(64), NOON.plusSeconds(900));
    assertThat(other.use(UUID.randomUUID(), owner, NOON)).isFalse();
  }

  @Test
  void use_afterItExpires_fails() {
    assertThat(state.use(location, owner, NOON.plusSeconds(900))).isFalse();
    assertThat(state.getExpiresAt()).isEqualTo(NOON.plusSeconds(900));
  }

  @Test
  void release_letsItBeUsedOnceMore_untilItExpires() {
    assertThat(state.use(location, owner, NOON)).isTrue();
    state.release();
    assertThat(state.use(location, owner, NOON)).isTrue();
    state.release();
    assertThat(state.use(location, owner, NOON.plusSeconds(900))).isFalse();
  }
}
