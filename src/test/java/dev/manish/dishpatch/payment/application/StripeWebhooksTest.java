package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.stripe.net.Webhook;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.StripeWebhooks.Receipt;
import dev.manish.dishpatch.payment.domain.UnroutedStripeEvent;
import dev.manish.dishpatch.payment.domain.UnroutedStripeEvent.Endpoint;
import dev.manish.dishpatch.payment.infrastructure.ConnectedAccountDirectory;
import dev.manish.dishpatch.payment.infrastructure.ConnectedAccountDirectory.Owner;
import dev.manish.dishpatch.payment.infrastructure.StripePlatformProperties;
import dev.manish.dishpatch.payment.infrastructure.UnroutedStripeEventRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.json.JsonMapper;

/** Webhook signatures checked by Stripe's SDK, with payloads signed the way Stripe signs them. */
class StripeWebhooksTest {

  private static final String CONNECT_SECRET = TestData.secret("whsec_", 32);
  private static final String PLATFORM_SECRET = TestData.secret("whsec_", 32);
  private static final Instant NOW = Instant.parse("2027-03-15T16:00:00Z");
  private static final String ACCOUNT = "acct_1Known";
  private static final String EVENT =
      """
      {"id":"evt_1","object":"event","type":"payment_intent.succeeded","account":"acct_1Known",\
      "data":{"object":{"id":"pi_1","object":"payment_intent"}}}\
      """;
  private static final String FEE_EVENT =
      """
      {"id":"evt_fee","object":"event","type":"application_fee.created",\
      "data":{"object":{"id":"fee_1","object":"application_fee","account":"acct_1Known"}}}\
      """;

  private final UUID tenant = UUID.randomUUID();
  private final UUID location = UUID.randomUUID();
  private final ConnectedAccountDirectory accounts = mock(ConnectedAccountDirectory.class);
  private final StripeEventInbox inbox = mock(StripeEventInbox.class);
  private final UnroutedStripeEventRepository unrouted = mock(UnroutedStripeEventRepository.class);
  private final StripeWebhooks webhooks =
      new StripeWebhooks(
          new StripePlatformProperties(
              TestData.secret("sk_test_", 24),
              TestData.secret("pk_test_", 24),
              PLATFORM_SECRET,
              CONNECT_SECRET,
              null),
          accounts,
          inbox,
          unrouted,
          JsonMapper.shared(),
          Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void knownAccount() {
    when(accounts.find(ACCOUNT)).thenReturn(Optional.of(new Owner(tenant, location)));
  }

  @Test
  void connect_storesTheEventUnderTheAccountsRestaurantAndLocation() {
    AtomicReference<UUID> boundTenant = new AtomicReference<>();
    doAnswer(
            call -> {
              boundTenant.set(TenantContext.require());
              return null;
            })
        .when(inbox)
        .store(any(), any(), any(), any());

    assertThat(webhooks.receiveConnect(bytes(EVENT), signed(EVENT, NOW, CONNECT_SECRET)))
        .isEqualTo(Receipt.STORED);

    verify(inbox).store(eq(location), eq("evt_1"), eq("payment_intent.succeeded"), any());
    assertThat(boundTenant.get()).isEqualTo(tenant);
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void platform_routesAnApplicationFeeByTheAccountOnTheFee() {
    assertThat(webhooks.receivePlatform(bytes(FEE_EVENT), signed(FEE_EVENT, NOW, PLATFORM_SECRET)))
        .isEqualTo(Receipt.STORED);

    verify(inbox).store(eq(location), eq("evt_fee"), eq("application_fee.created"), any());
  }

  @Test
  void eachEndpoint_acceptsOnlyItsOwnSigningSecret() {
    assertRefused(() -> webhooks.receiveConnect(bytes(EVENT), signed(EVENT, NOW, PLATFORM_SECRET)));
    assertRefused(
        () -> webhooks.receivePlatform(bytes(FEE_EVENT), signed(FEE_EVENT, NOW, CONNECT_SECRET)));
    verifyNoInteractions(inbox);
  }

  @Test
  void unknownAccount_isKeptAside_andNotProcessed() {
    String unknown = EVENT.replace(ACCOUNT, "acct_1Stranger");

    assertThat(webhooks.receiveConnect(bytes(unknown), signed(unknown, NOW, CONNECT_SECRET)))
        .isEqualTo(Receipt.UNROUTED);

    verifyNoInteractions(inbox);
    verify(unrouted)
        .saveAndFlush(
            argThat((UnroutedStripeEvent event) ->
                event.getExternalEventId().equals("evt_1")
                    && event.getEndpoint() == Endpoint.CONNECT
                    && event.getAccountId().equals("acct_1Stranger")));
  }

  @Test
  void eventNamingNoAccount_isOnlyLogged() {
    String platformOnly =
        """
        {"id":"evt_2","object":"event","type":"balance.available","data":{"object":{}}}\
        """;

    assertThat(
            webhooks.receivePlatform(
                bytes(platformOnly), signed(platformOnly, NOW, PLATFORM_SECRET)))
        .isEqualTo(Receipt.IGNORED);

    verifyNoInteractions(unrouted, inbox);
    verify(accounts, never()).find(anyString());
  }

  @Test
  void redeliveries_areAnsweredWithoutStoringAgain() {
    doThrow(violation(StripeWebhooks.EVENT_ID_CONSTRAINT))
        .when(inbox)
        .store(any(), any(), any(), any());
    when(unrouted.saveAndFlush(any()))
        .thenThrow(violation(StripeWebhooks.UNROUTED_EVENT_ID_CONSTRAINT));
    String unknown = EVENT.replace(ACCOUNT, "acct_1Stranger");

    assertThat(webhooks.receiveConnect(bytes(EVENT), signed(EVENT, NOW, CONNECT_SECRET)))
        .isEqualTo(Receipt.REDELIVERED);
    assertThat(webhooks.receiveConnect(bytes(unknown), signed(unknown, NOW, CONNECT_SECRET)))
        .isEqualTo(Receipt.REDELIVERED);
  }

  @Test
  void otherIntegrityFailures_arePassedOn_soStripeRetries() {
    DataIntegrityViolationException other =
        violation("fk_integration_events_tenant_id_location_id");
    doThrow(other).when(inbox).store(any(), any(), any(), any());

    assertThatThrownBy(
            () -> webhooks.receiveConnect(bytes(EVENT), signed(EVENT, NOW, CONNECT_SECRET)))
        .isSameAs(other);
    assertThat(TenantContext.current()).isEmpty();
  }

  @Test
  void refusesTamperedBodiesMissingSignaturesAndReplays() {
    assertRefused(() ->
        webhooks.receiveConnect(
            bytes(EVENT.replace("evt_1", "evt_2")), signed(EVENT, NOW, CONNECT_SECRET)));
    assertRefused(() -> webhooks.receiveConnect(bytes(EVENT), ""));
    Instant stale = NOW.minusSeconds(StripeWebhooks.TOLERANCE_SECONDS + 1);
    assertRefused(
        () -> webhooks.receiveConnect(bytes(EVENT), signed(EVENT, stale, CONNECT_SECRET)));
    verifyNoInteractions(inbox, unrouted);
  }

  @Test
  void refusesSignedBodiesThatAreNotEvents() {
    for (String notAnEvent : new String[] {"", "null", "{}", "not json", "[]"}) {
      assertRefused(() ->
          webhooks.receiveConnect(bytes(notAnEvent), signed(notAnEvent, NOW, CONNECT_SECRET)));
    }
    verifyNoInteractions(inbox, unrouted);
  }

  @Test
  void refusesBodiesOverTheLimit_evenWhenSigned_likeWrongSignatures() {
    String atLimit = padded(StripeWebhooks.MAX_BODY_BYTES);
    String over = padded(StripeWebhooks.MAX_BODY_BYTES + 1);

    assertRefused(() -> webhooks.receiveConnect(bytes(over), signed(over, NOW, CONNECT_SECRET)));
    verifyNoInteractions(inbox, unrouted);

    webhooks.receiveConnect(bytes(atLimit), signed(atLimit, NOW, CONNECT_SECRET));
    verify(inbox).store(eq(location), eq("evt_1"), eq("payment_intent.succeeded"), any());
  }

  /** The event with spaces after it, up to a number of bytes; JSON ignores them. */
  private static String padded(int length) {
    return EVENT + " ".repeat(length - bytes(EVENT).length);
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

  private static void assertRefused(Runnable attempt) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID));
  }
}
