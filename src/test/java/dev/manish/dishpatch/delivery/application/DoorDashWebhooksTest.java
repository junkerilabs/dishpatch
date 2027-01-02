package dev.manish.dishpatch.delivery.application;

import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.CREDENTIALS;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.LOCATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.WEBHOOK_AUTHORIZATION;
import static dev.manish.dishpatch.delivery.application.DeliveryFixtures.delivery;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.delivery.application.DoorDashWebhooks.Receipt;
import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryErrorCode;
import dev.manish.dishpatch.delivery.domain.DeliveryEvent;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

class DoorDashWebhooksTest {

  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final DeliveryRecords records = mock(DeliveryRecords.class);
  private final DeliveryEventInbox inbox = mock(DeliveryEventInbox.class);
  private final DoorDashWebhooks webhooks =
      new DoorDashWebhooks(integrations, records, inbox, JsonMapper.shared());
  private final Delivery delivery = delivery(DeliveryStatus.WAITING_FOR_DRIVER);

  @BeforeEach
  void connected() {
    given(integrations.tenantOf(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.of(UUID.randomUUID()));
    given(integrations.credentials(LOCATION, IntegrationProvider.DOORDASH))
        .willReturn(Optional.of(CREDENTIALS));
    given(records.byId(delivery.getId())).willReturn(Optional.of(delivery));
  }

  @Test
  void eventAboutDeliveryBookedHere_isStoredOnce() {
    byte[] event = event(delivery.getExternalId());

    assertThat(webhooks.receive(LOCATION, WEBHOOK_AUTHORIZATION, event)).isEqualTo(Receipt.STORED);

    willThrow(
            new DataIntegrityViolationException(
                "violates \"%s\"".formatted(DoorDashWebhooks.EVENT_CONSTRAINT)))
        .given(inbox)
        .store(any());
    assertThat(webhooks.receive(LOCATION, WEBHOOK_AUTHORIZATION, event))
        .isEqualTo(Receipt.REPEATED);
  }

  @Test
  void anotherFailureToStore_isNotTakenForRepeat() {
    willThrow(new DataIntegrityViolationException("violates another constraint"))
        .given(inbox)
        .store(any());

    assertThatExceptionOfType(DataIntegrityViolationException.class)
        .isThrownBy(() ->
            webhooks.receive(LOCATION, WEBHOOK_AUTHORIZATION, event(delivery.getExternalId())));
  }

  @Test
  void wrongMissingOrForeignValue_andTooLongBody_getTheSameRefusal() {
    byte[] event = event(delivery.getExternalId());

    refused(LOCATION, "", event);
    refused(LOCATION, TestData.secret("Basic ", 40), event);
    refused(UUID.randomUUID(), WEBHOOK_AUTHORIZATION, event);
    refused(LOCATION, WEBHOOK_AUTHORIZATION, new byte[DoorDashWebhooks.MAX_BODY_BYTES + 1]);
    verify(inbox, never()).store(any(DeliveryEvent.class));
  }

  @Test
  void callWithoutValue_orTooLongBody_isRefusedBeforeAnythingIsLookedUp() {
    refused(LOCATION, " ", event(delivery.getExternalId()));
    refused(LOCATION, WEBHOOK_AUTHORIZATION, new byte[DoorDashWebhooks.MAX_BODY_BYTES + 1]);

    verifyNoInteractions(integrations, records, inbox);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not json",
        "null",
        "{}",
        "{\"event_name\":\"DROP TABLE\",\"created_at\":\"2026-12-26T18:00:00Z\"}",
        "{\"event_name\":\"DASHER_PICKED_UP\",\"created_at\":\"yesterday\"}"
      })
  void anythingButDeliveryEvent_isAcknowledgedAndIgnored(String body) {
    assertThat(
            webhooks.receive(
                LOCATION, WEBHOOK_AUTHORIZATION, body.getBytes(StandardCharsets.UTF_8)))
        .isEqualTo(Receipt.IGNORED);
  }

  @Test
  void deliveriesNotBookedHere_areAcknowledgedAndIgnored() {
    Delivery elsewhere =
        new Delivery(UUID.randomUUID(), UUID.randomUUID(), Money.of("4.99", "USD"));
    UUID elsewhereId = UUID.randomUUID();
    given(records.byId(elsewhereId)).willReturn(Optional.of(elsewhere));

    for (String id : new String[] {"D-12345", UUID.randomUUID().toString(), "" + elsewhereId}) {
      assertThat(webhooks.receive(LOCATION, WEBHOOK_AUTHORIZATION, event(id)))
          .isEqualTo(Receipt.IGNORED);
    }
  }

  private void refused(UUID location, String authorization, byte[] body) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> webhooks.receive(location, authorization, body))
        .extracting(DomainException::code)
        .isEqualTo(DeliveryErrorCode.DELIVERY_WEBHOOK_REFUSED);
  }

  private static byte[] event(String externalId) {
    String json =
        """
        {"created_at": "2026-12-26T18:20:00.123456Z", "event_name": "DASHER_PICKED_UP",
         "external_delivery_id": "%s", "dasher_name": "Sam", "fee": 975}
        """;
    return json.formatted(externalId).getBytes(StandardCharsets.UTF_8);
  }
}
