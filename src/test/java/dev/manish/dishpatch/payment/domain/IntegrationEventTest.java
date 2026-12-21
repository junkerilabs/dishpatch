package dev.manish.dishpatch.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.payment.domain.IntegrationEvent.Direction;
import dev.manish.dishpatch.payment.domain.IntegrationEvent.Status;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntegrationEventTest {

  private static final UUID LOCATION = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-12-19T12:00:00Z");

  @Test
  void received_waitsWithTheProviderId_andCopiesThePayload() {
    Map<String, Object> payload = new HashMap<>(Map.of("id", "evt_1"));

    IntegrationEvent event =
        IntegrationEvent.received(
            LOCATION, IntegrationProvider.STRIPE, "evt_1", "payment_intent.succeeded", payload);
    payload.put("changed", true);

    assertThat(event.getLocationId()).isEqualTo(LOCATION);
    assertThat(event.getProvider()).isEqualTo(IntegrationProvider.STRIPE);
    assertThat(event.getDirection()).isEqualTo(Direction.INBOUND);
    assertThat(event.getExternalEventId()).contains("evt_1");
    assertThat(event.getEventType()).isEqualTo("payment_intent.succeeded");
    assertThat(event.getPayload()).containsOnlyKeys("id");
    assertThat(event.getStatus()).isEqualTo(Status.RECEIVED);
    assertThat(event.getAttempts()).isZero();
    assertThat(event.getError()).isEmpty();
    assertThat(event.getProcessedAt()).isEmpty();
  }

  @Test
  void received_keepsNullFieldsOfTheProviderBody() {
    Map<String, Object> payload = new HashMap<>();
    payload.put("id", "evt_1");
    payload.put("customer", null);

    IntegrationEvent event =
        IntegrationEvent.received(
            LOCATION, IntegrationProvider.STRIPE, "evt_1", "charge.refunded", payload);

    assertThat(event.getPayload()).containsEntry("customer", null).containsEntry("id", "evt_1");
  }

  @Test
  void finish_withoutTime_leavesTheEventWaiting() {
    IntegrationEvent event = event();

    assertThatThrownBy(() -> event.markProcessed(null)).isInstanceOf(NullPointerException.class);
    assertThat(event.getStatus()).isEqualTo(Status.RECEIVED);
    assertThat(event.getProcessedAt()).isEmpty();
  }

  @Test
  void sent_hasNoProviderId() {
    IntegrationEvent event =
        IntegrationEvent.sent(
            LOCATION, IntegrationProvider.STRIPE, "refund.create", Map.of("amount", 500));

    assertThat(event.getDirection()).isEqualTo(Direction.OUTBOUND);
    assertThat(event.getExternalEventId()).isEmpty();
  }

  @Test
  void markProcessed_andMarkIgnored_finishTheEventOnce() {
    IntegrationEvent processed = event();
    processed.markProcessed(NOW);
    IntegrationEvent ignored = event();
    ignored.markIgnored(NOW);

    assertThat(processed.getStatus()).isEqualTo(Status.PROCESSED);
    assertThat(processed.getProcessedAt()).contains(NOW);
    assertThat(ignored.getStatus()).isEqualTo(Status.IGNORED);
    assertThatThrownBy(() -> processed.markIgnored(NOW)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void recordFailedAttempt_keepsTheEventWaiting_andMarkFailedGivesUp() {
    IntegrationEvent event = event();

    event.recordFailedAttempt("  timeout  ");
    assertThat(event.getStatus()).isEqualTo(Status.RECEIVED);
    assertThat(event.getAttempts()).isEqualTo(1);
    assertThat(event.getError()).contains("timeout");

    event.markFailed("still failing", NOW);
    assertThat(event.getStatus()).isEqualTo(Status.FAILED);
    assertThat(event.getAttempts()).isEqualTo(2);
    assertThat(event.getError()).contains("still failing");
    assertThat(event.getProcessedAt()).contains(NOW);
  }

  @Test
  void failure_withLongOrBlankReason_keepsShortReadableError() {
    IntegrationEvent event = event();

    event.recordFailedAttempt("x".repeat(IntegrationEvent.MAX_ERROR_LENGTH + 10));
    assertThat(event.getError())
        .hasValueSatisfying(error -> assertThat(error).hasSize(IntegrationEvent.MAX_ERROR_LENGTH));

    event.recordFailedAttempt(" ");
    assertThat(event.getError()).contains("Unknown error");
    event.recordFailedAttempt(null);
    assertThat(event.getError()).contains("Unknown error");
  }

  private static IntegrationEvent event() {
    return IntegrationEvent.received(
        LOCATION,
        IntegrationProvider.STRIPE,
        "evt_%s".formatted(UUID.randomUUID()),
        "charge.refunded",
        Map.of());
  }
}
