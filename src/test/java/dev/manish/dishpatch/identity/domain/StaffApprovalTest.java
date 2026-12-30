package dev.manish.dishpatch.identity.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.ApprovedAction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StaffApprovalTest {

  private static final Instant NOW = Instant.parse("2027-03-15T12:00:00Z");
  private static final UUID WORKER = UUID.randomUUID();
  private static final Optional<UUID> ORDER = Optional.of(UUID.randomUUID());

  private static final Optional<BigDecimal> NONE = Optional.empty();

  private final StaffApproval approval =
      new StaffApproval(
          new StaffApproval.Request(
              ApprovedAction.CANCEL_ORDER, ORDER, NONE, WORKER, UUID.randomUUID()),
          UUID.randomUUID(),
          NOW.plusSeconds(300));

  @Test
  void use_allowsWhatWasAsked_once() {
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, NONE, WORKER, NOW)).isTrue();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, NONE, WORKER, NOW)).isFalse();
  }

  @Test
  void use_refusesAnythingElse_andStaysUnused() {
    Optional<UUID> another = Optional.of(UUID.randomUUID());

    assertThat(approval.use(ApprovedAction.DISCOUNT, ORDER, NONE, WORKER, NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, another, NONE, WORKER, NOW)).isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, Optional.empty(), NONE, WORKER, NOW))
        .isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, NONE, UUID.randomUUID(), NOW))
        .isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, NONE, WORKER, NOW.plusSeconds(300)))
        .isFalse();
    assertThat(approval.use(ApprovedAction.CANCEL_ORDER, ORDER, NONE, WORKER, NOW.plusSeconds(299)))
        .isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"5.01", "50", "4.99", "0"})
  void use_isForTheAmountTheManagerSaw(String other) {
    StaffApproval discount = approvalOf(Optional.of(new BigDecimal("5.00")));

    assertThat(useFor(discount, Optional.of(new BigDecimal(other)))).isFalse();
    assertThat(useFor(discount, NONE)).isFalse();
    assertThat(useFor(discount, Optional.of(new BigDecimal("5")))).isTrue();
  }

  @Test
  void use_withoutAnAmount_isForNoMoney() {
    StaffApproval noAmount = approvalOf(NONE);

    assertThat(useFor(noAmount, Optional.of(BigDecimal.ZERO))).isFalse();
    assertThat(useFor(noAmount, Optional.of(BigDecimal.ONE))).isFalse();
    assertThat(useFor(noAmount, NONE)).isTrue();
  }

  @Test
  void describe_namesTheOrderAndTheAmount() {
    UUID device = UUID.randomUUID();
    Optional<BigDecimal> amount = Optional.of(new BigDecimal("5.00"));

    assertThat(
            new StaffApproval.Request(ApprovedAction.DISCOUNT, ORDER, amount, WORKER, device)
                .describe())
        .isEqualTo("DISCOUNT, order %s, 5.00".formatted(ORDER.orElseThrow()));
    assertThat(
            new StaffApproval.Request(
                    ApprovedAction.CASH_DRAWER, Optional.empty(), NONE, WORKER, device)
                .describe())
        .isEqualTo("CASH_DRAWER");
  }

  private static StaffApproval approvalOf(Optional<BigDecimal> amount) {
    return new StaffApproval(
        new StaffApproval.Request(
            ApprovedAction.DISCOUNT, ORDER, amount, WORKER, UUID.randomUUID()),
        UUID.randomUUID(),
        NOW.plusSeconds(300));
  }

  private static boolean useFor(StaffApproval approval, Optional<BigDecimal> amount) {
    return approval.use(ApprovedAction.DISCOUNT, ORDER, amount, WORKER, NOW);
  }
}
