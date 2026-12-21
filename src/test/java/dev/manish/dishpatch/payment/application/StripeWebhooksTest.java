package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.stripe.net.Webhook;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

/** Webhook signatures checked by Stripe's SDK, with payloads signed the way Stripe signs them. */
class StripeWebhooksTest {

  private static final String SECRET = TestData.secret("whsec_", 32);
  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final String EVENT =
      """
      {"id":"evt_1","object":"event","type":"payment_intent.succeeded",\
      "data":{"object":{"id":"pi_1","object":"payment_intent"}}}\
      """;

  private final UUID location = UUID.randomUUID();
  private final LocationIntegrations integrations = mock(LocationIntegrations.class);
  private final StripeEventInbox inbox = mock(StripeEventInbox.class);
  private final StripeWebhooks webhooks =
      new StripeWebhooks(
          integrations, inbox, JsonMapper.shared(), Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void configureLocation() {
    when(integrations.tenantOf(location)).thenReturn(Optional.of(UUID.randomUUID()));
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(
            Optional.of(
                new IntegrationCredentials(
                    location,
                    IntegrationProvider.STRIPE,
                    Map.of(),
                    Map.of(StripeWebhooks.WEBHOOK_SECRET_PROPERTY, SECRET))));
  }

  @Test
  void receive_storesEventsStripeSigned() {
    assertThat(webhooks.receive(location, bytes(EVENT), signed(EVENT, NOW, SECRET))).isTrue();

    verify(inbox).store(eq(location), eq("evt_1"), eq("payment_intent.succeeded"), any());
  }

  @Test
  void receive_answersRedeliveriesWithoutStoringThemAgain() {
    doThrow(violation(StripeWebhooks.EVENT_ID_CONSTRAINT))
        .when(inbox)
        .store(any(), any(), any(), any());

    assertThat(webhooks.receive(location, bytes(EVENT), signed(EVENT, NOW, SECRET))).isFalse();
  }

  @Test
  void receive_passesOnOtherIntegrityFailures_soStripeRetries() {
    DataIntegrityViolationException other =
        violation("fk_integration_events_tenant_id_location_id");
    doThrow(other).when(inbox).store(any(), any(), any(), any());

    assertThatThrownBy(() -> webhooks.receive(location, bytes(EVENT), signed(EVENT, NOW, SECRET)))
        .isSameAs(other);
  }

  @Test
  void receive_refusesLocationsWithNoWebhookSecret_asNotConfigured() {
    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(
            Optional.of(
                new IntegrationCredentials(
                    location, IntegrationProvider.STRIPE, Map.of(), Map.of())));

    assertRefused(
        () -> webhooks.receive(location, bytes(EVENT), signed(EVENT, NOW, SECRET)),
        PaymentErrorCode.PAYMENTS_NOT_CONFIGURED);
    verifyNoInteractions(inbox);
  }

  @Test
  void receive_refusesWrongSecretsTamperedBodiesAndMissingSignatures() {
    assertRefused(
        () ->
            webhooks.receive(
                location, bytes(EVENT), signed(EVENT, NOW, TestData.secret("whsec_", 32))),
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
    assertRefused(
        () ->
            webhooks.receive(
                location, bytes(EVENT.replace("evt_1", "evt_2")), signed(EVENT, NOW, SECRET)),
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
    assertRefused(
        () -> webhooks.receive(location, bytes(EVENT), ""),
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
    verifyNoInteractions(inbox);
  }

  @Test
  void receive_refusesReplaysOutsideTheTolerance() {
    Instant stale = NOW.minusSeconds(StripeWebhooks.TOLERANCE_SECONDS + 1);

    assertRefused(
        () -> webhooks.receive(location, bytes(EVENT), signed(EVENT, stale, SECRET)),
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
  }

  @Test
  void receive_refusesSignedBodiesThatAreNotEvents() {
    String notJson = "not json";

    assertRefused(
        () -> webhooks.receive(location, bytes(notJson), signed(notJson, NOW, SECRET)),
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
  }

  @Test
  void receive_refusesSignedBodiesWithNoEventInThem() {
    for (String notAnEvent : new String[] {"", "null", "{}"}) {
      assertRefused(
          () -> webhooks.receive(location, bytes(notAnEvent), signed(notAnEvent, NOW, SECRET)),
          PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID);
    }
    verifyNoInteractions(inbox);
  }

  @Test
  void receive_refusesUnknownLocationsAndLocationsWithoutStripe() {
    UUID unknown = UUID.randomUUID();
    when(integrations.tenantOf(unknown)).thenReturn(Optional.empty());
    assertRefused(
        () -> webhooks.receive(unknown, bytes(EVENT), signed(EVENT, NOW, SECRET)),
        PlatformErrorCode.NOT_FOUND);

    when(integrations.credentials(location, IntegrationProvider.STRIPE))
        .thenReturn(Optional.empty());
    assertRefused(
        () -> webhooks.receive(location, bytes(EVENT), signed(EVENT, NOW, SECRET)),
        PaymentErrorCode.PAYMENTS_NOT_CONFIGURED);
  }

  /** A Stripe-Signature header as Stripe builds it, with the SDK's own HMAC helper. */
  static String signed(String payload, Instant at, String secret) {
    try {
      long timestamp = at.getEpochSecond();
      String signature =
          Webhook.Util.computeHmacSha256(secret, "%d.%s".formatted(timestamp, payload));
      return "t=%d,v1=%s".formatted(timestamp, signature);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static DataIntegrityViolationException violation(String constraint) {
    return new DataIntegrityViolationException(
        "could not execute statement",
        new ConstraintViolationException("violated", new SQLException("violated"), constraint));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static void assertRefused(Runnable attempt, ErrorCode code) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }
}
