package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StripeEventProcessorTest {

  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");

  private final IntegrationEventRepository events = mock(IntegrationEventRepository.class);
  private final StripeEventProcessor processor =
      new StripeEventProcessor(events, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void process_ignoresEventsWithNoHandler_once() {
    IntegrationEvent event = spy(received());
    UUID id = UUID.randomUUID();
    when(events.findById(id)).thenReturn(Optional.of(event));

    processor.process(id);
    processor.process(id);

    verify(event, times(1)).markIgnored(NOW);
    assertThat(event.getStatus()).isEqualTo(IntegrationEvent.Status.IGNORED);
  }

  @Test
  void process_doesNothingForEventsThatAreGone() {
    UUID id = UUID.randomUUID();
    when(events.findById(id)).thenReturn(Optional.empty());

    processor.process(id);

    verify(events).findById(id);
    verifyNoMoreInteractions(events);
  }

  private static IntegrationEvent received() {
    return IntegrationEvent.received(
        UUID.randomUUID(), IntegrationProvider.STRIPE, "evt_1", "charge.updated", Map.of());
  }
}
