package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.identity.domain.OperatorAuditEvent;
import dev.manish.dishpatch.identity.infrastructure.OperatorLockouts;
import dev.manish.dishpatch.shared.security.AuditEvent.Outcome;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;

class OperatorFailuresTest {

  private final ApplicationEventPublisher events = mock();
  private final OperatorFailures failures =
      new OperatorFailures(
          mock(OperatorLockouts.class),
          new OperatorSignInProperties(
              new SignInProperties.Lockout(3, Duration.ofMinutes(5), Duration.ofHours(24)),
              Duration.ofHours(8),
              Duration.ofHours(12)),
          events,
          mock(TransactionTemplate.class),
          Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));

  @Test
  void auditOperator_recordsTheActorAndTheTargetOperator() {
    UUID actor = UUID.randomUUID();
    UUID operator = UUID.randomUUID();

    failures.auditOperator("OPERATOR_DISABLED", Outcome.SUCCESS, actor, operator);

    ArgumentCaptor<OperatorAuditEvent> published =
        ArgumentCaptor.forClass(OperatorAuditEvent.class);
    verify(events).publishEvent(published.capture());
    assertThat(published.getValue().operatorId()).isEqualTo(actor);
    assertThat(published.getValue().event().actorId()).isEqualTo(actor);
    assertThat(published.getValue().event().targetType()).isEqualTo("operator");
    assertThat(published.getValue().event().targetId()).isEqualTo(operator.toString());
  }

  @Test
  void auditOperator_withoutAnActor_isRefusedAndPublishesNothing() {
    UUID operator = UUID.randomUUID();

    assertThatNullPointerException()
        .isThrownBy(
            () -> failures.auditOperator("OPERATOR_DISABLED", Outcome.SUCCESS, null, operator))
        .withMessage("actorId");
    verifyNoInteractions(events);
  }

  @Test
  void auditOperator_withoutTheTargetOperator_isRefusedAndPublishesNothing() {
    UUID actor = UUID.randomUUID();

    assertThatNullPointerException()
        .isThrownBy(() -> failures.auditOperator("OPERATOR_DISABLED", Outcome.SUCCESS, actor, null))
        .withMessage("operatorId");
    verifyNoInteractions(events);
  }
}
