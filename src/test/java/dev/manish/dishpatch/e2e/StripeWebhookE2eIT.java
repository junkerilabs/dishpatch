package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.net.Webhook;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * A location's Stripe account calls its webhook over real HTTP (KAN-114): a signed event is stored
 * once, a redelivery is answered without a second row, and a tampered body is refused.
 */
class StripeWebhookE2eIT extends ApiE2eTest {

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private DataSource dataSource;

  @Test
  void signedEvents_areStoredOnce_andTamperedWronglySignedOrUnsignedOnesAreRefused() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String eventId = "evt_%s".formatted(TestData.hex(24));
    String event =
        """
        {"id":"%s","object":"event","type":"charge.updated","data":{"object":{}}}\
        """
            .formatted(eventId);
    ApiSession stripe = browser(tenant);

    deliver(stripe, location, event, signed(event)).expectStatus().isOk();
    deliver(stripe, location, event, signed(event)).expectStatus().isOk();
    deliver(stripe, location, event.replace("charge.updated", "charge.refunded"), signed(event))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("WEBHOOK_SIGNATURE_INVALID");
    deliver(stripe, location, event, signed(event, TestData.secret("whsec_", 32)))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("WEBHOOK_SIGNATURE_INVALID");
    stripe
        .send(
            HttpMethod.POST,
            "/webhooks/stripe/%s".formatted(location),
            event.getBytes(StandardCharsets.UTF_8),
            headers -> {})
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("WEBHOOK_SIGNATURE_INVALID");
    deliver(stripe, UUID.randomUUID(), event, signed(event)).expectStatus().isNotFound();

    assertThat(
            JdbcClient.create(dataSource)
                .sql("select count(*) from integration_events where external_event_id = ?")
                .param(eventId)
                .query(Integer.class)
                .single())
        .isOne();
  }

  private static ResponseSpec deliver(
      ApiSession session, UUID location, String event, String signature) {
    return session.send(
        HttpMethod.POST,
        "/webhooks/stripe/%s".formatted(location),
        event.getBytes(StandardCharsets.UTF_8),
        headers -> headers.set("Stripe-Signature", signature));
  }

  private static String signed(String payload) {
    return signed(payload, StripeStub.WEBHOOK_SECRET);
  }

  private static String signed(String payload, String secret) {
    try {
      long timestamp = Instant.now().getEpochSecond();
      String signature =
          Webhook.Util.computeHmacSha256(secret, "%d.%s".formatted(timestamp, payload));
      return "t=%d,v1=%s".formatted(timestamp, signature);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
