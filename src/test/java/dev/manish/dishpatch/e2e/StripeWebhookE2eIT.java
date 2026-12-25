package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.net.Webhook;
import dev.manish.dishpatch.payment.application.StripeWebhooks;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Stripe calls the platform's Connect and platform webhooks over real HTTP (KAN-217): a signed
 * event is stored once under the restaurant and location whose connected account it names, a
 * redelivery is answered without a second row, an event for an unknown account is kept aside, and a
 * tampered, wrongly signed, unsigned or stale delivery is refused.
 */
class StripeWebhookE2eIT extends ApiE2eTest {

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private DataSource dataSource;

  @Test
  void connectEvents_areStoredOnceUnderTheirLocation_andBadDeliveriesAreRefused() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event = StripeStub.fromAccount(location, chargeUpdated(eventId));
    ApiSession stripe = browser(tenant);

    StripeStub.deliver(stripe, event, StripeStub.signed(event)).expectStatus().isOk();
    StripeStub.deliver(stripe, event, StripeStub.signed(event)).expectStatus().isOk();
    refused(
        StripeStub.deliver(
            stripe, event.replace("charge.updated", "charge.refunded"), StripeStub.signed(event)));
    refused(
        StripeStub.deliver(stripe, event, StripeStub.signed(event, TestData.secret("whsec_", 32))));
    refused(
        StripeStub.deliver(
            stripe, event, StripeStub.signed(event, StripeStub.PLATFORM_WEBHOOK_SECRET)));
    refused(StripeStub.deliver(stripe, event, signedAt(event, Instant.now().minusSeconds(3600))));
    refused(
        stripe.send(
            HttpMethod.POST,
            "/webhooks/stripe/connect",
            event.getBytes(StandardCharsets.UTF_8),
            headers -> {}));
    // Too long to be Stripe's, though signed: the same answer, so a caller learns nothing.
    String tooLong = event + " ".repeat(StripeWebhooks.MAX_BODY_BYTES);
    refused(StripeStub.deliver(stripe, tooLong, StripeStub.signed(tooLong)));

    JdbcClient jdbc = JdbcClient.create(dataSource);
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from integration_events
                     where tenant_id = ? and location_id = ? and external_event_id = ?
                    """)
                .params(tenant.getId(), location, eventId)
                .query(Integer.class)
                .single())
        .isOne();
  }

  @Test
  void eventsForAnUnknownAccount_areKeptAsideOnce_andNotProcessed() {
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event =
        "{\"account\":\"acct_%s\",%s"
            .formatted(TestData.hex(16), chargeUpdated(eventId).substring(1));
    ApiSession stripe = browser(newTenant());

    StripeStub.deliver(stripe, event, StripeStub.signed(event)).expectStatus().isOk();
    StripeStub.deliver(stripe, event, StripeStub.signed(event)).expectStatus().isOk();

    JdbcClient jdbc = JdbcClient.create(dataSource);
    assertThat(count(jdbc, "stripe_unrouted_events", eventId)).isOne();
    assertThat(count(jdbc, "integration_events", eventId)).isZero();
  }

  @Test
  void platformEventsNamingNoAccount_areAnswered_butNeverKept() {
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event =
        """
        {"id":"%s","object":"event","type":"balance.available","data":{"object":{}}}\
        """
            .formatted(eventId);
    ApiSession stripe = browser(newTenant());

    StripeStub.deliverToPlatform(
            stripe, event, StripeStub.signed(event, StripeStub.PLATFORM_WEBHOOK_SECRET))
        .expectStatus()
        .isOk();

    JdbcClient jdbc = JdbcClient.create(dataSource);
    assertThat(count(jdbc, "stripe_unrouted_events", eventId)).isZero();
    assertThat(count(jdbc, "integration_events", eventId)).isZero();
  }

  @Test
  void platformEvents_areRoutedByTheAccountOnTheApplicationFee() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event =
        """
        {"id":"%s","object":"event","type":"application_fee.created","data":{"object":\
        {"id":"fee_%s","object":"application_fee","account":"%s","amount":100}}}\
        """
            .formatted(eventId, TestData.hex(16), StripeStub.accountId(location));
    ApiSession stripe = browser(tenant);

    refused(StripeStub.deliverToPlatform(stripe, event, StripeStub.signed(event)));
    StripeStub.deliverToPlatform(
            stripe, event, StripeStub.signed(event, StripeStub.PLATFORM_WEBHOOK_SECRET))
        .expectStatus()
        .isOk();

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select location_id from integration_events
                     where tenant_id = ? and external_event_id = ?
                    """)
                .params(tenant.getId(), eventId)
                .query(UUID.class)
                .single())
        .isEqualTo(location);
  }

  @Test
  void oneEventId_isStoredOncePerRestaurant_soAnotherRestaurantKeepsItsOwnCopy() {
    Tenant first = newTenant();
    Tenant second = newTenant();
    UUID firstLocation = stripeAccounts.saveLocation(first);
    UUID firstOtherLocation = stripeAccounts.saveLocation(first);
    UUID secondLocation = stripeAccounts.saveLocation(second);
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event = chargeUpdated(eventId);

    StripeStub.deliverFrom(browser(first), firstLocation, event).expectStatus().isOk();
    StripeStub.deliverFrom(browser(second), secondLocation, event).expectStatus().isOk();
    StripeStub.deliverFrom(browser(first), firstOtherLocation, event).expectStatus().isOk();

    assertThat(storedCopies(first, eventId)).isOne();
    assertThat(storedCopies(second, eventId)).isOne();
  }

  private static String chargeUpdated(String eventId) {
    String event =
        """
        {"id":"%s","object":"event","type":"charge.updated","data":{"object":{}}}\
        """;
    return event.formatted(eventId);
  }

  private static void refused(ResponseSpec response) {
    response
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("WEBHOOK_SIGNATURE_INVALID");
  }

  private static String signedAt(String payload, Instant at) {
    try {
      long timestamp = at.getEpochSecond();
      String signature =
          Webhook.Util.computeHmacSha256(
              StripeStub.WEBHOOK_SECRET, "%d.%s".formatted(timestamp, payload));
      return "t=%d,v1=%s".formatted(timestamp, signature);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static int count(JdbcClient jdbc, String table, String eventId) {
    String sql =
        switch (table) {
          case "stripe_unrouted_events" ->
              "select count(*) from stripe_unrouted_events where external_event_id = ?";
          default -> "select count(*) from integration_events where external_event_id = ?";
        };
    return jdbc.sql(sql).param(eventId).query(Integer.class).single();
  }

  private int storedCopies(Tenant tenant, String eventId) {
    return JdbcClient.create(dataSource)
        .sql(
            "select count(*) from integration_events where tenant_id = ? and external_event_id = ?")
        .params(tenant.getId(), eventId)
        .query(Integer.class)
        .single();
  }
}
