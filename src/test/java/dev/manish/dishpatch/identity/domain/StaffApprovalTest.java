package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.ApprovedAction;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StaffApprovalTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final UUID WORKER = UUID.randomUUID();
  private static final Optional<UUID> ORDER = Optional.of(UUID.randomUUID());

  private final StaffApproval approval =
      new StaffApproval(
          new StaffApproval.Request(ApprovedAction.CANCEL_ORDER, ORDER, WORKER, UUID.randomUUID()),
          UUID.randomUUID(),
          NOW.plusSeconds(300));

  @Test
  void use_allowsWhatWasAsked_once() {
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, WORKER, NOW)).isTrue();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, WORKER, NOW)).isFalse();
  }

  @Test
  void use_refusesAnythingElse_andStaysUnused() {
    Optional<UUID> another = Optional.of(UUID.randomUUID());

    assertThat(approval.use(ApprovedAction.DISCOUNT, ORDER, WORKER, NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, another, WORKER, NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, Optional.empty(), WORKER, NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, UUID.randomUUID(), NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, WORKER, NOW.plusSeconds(300)))
        .isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, WORKER, NOW.plusSeconds(299)))
        .isTrue();
  }
}
