package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import com.stripe.net.Webhook;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationIntegration;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationIntegrationRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.support.TwoTenants;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A location's Stripe account calls its webhook over real HTTP (KAN-114): a signed event is stored
 * once, a redelivery is answered without a second row, and a tampered body is refused.
 */
class StripeWebhookE2eIT extends ApiE2eTest {

  private static final String SECRET = "whsec_not_real";

  @Autowired private LocationRepository locations;
  @Autowired private LocationIntegrationRepository integrations;
  @Autowired private SecretCipher cipher;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void signedEvents_areStoredOnce_andTamperedOnesAreRefused() {
    Tenant tenant = newTenant();
    UUID location = saveLocationWithStripe(tenant);
    String eventId = "evt_" + UUID.randomUUID().toString().replace("-", "");
    String event =
        "{\"id\":\""
            + eventId
            + "\",\"object\":\"event\",\"type\":\"charge.updated\",\"data\":{\"object\":{}}}";
    ApiSession stripe = browser(tenant);

    deliver(stripe, location, event, signed(event)).expectStatus().isOk();
    deliver(stripe, location, event, signed(event)).expectStatus().isOk();
    deliver(stripe, location, event.replace("charge.updated", "charge.refunded"), signed(event))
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
        "/webhooks/stripe/" + location,
        event.getBytes(StandardCharsets.UTF_8),
        headers -> headers.set("Stripe-Signature", signature));
  }

  private static String signed(String payload) {
    try {
      long timestamp = Instant.now().getEpochSecond();
      return "t="
          + timestamp
          + ",v1="
          + Webhook.Util.computeHmacSha256(SECRET, timestamp + "." + payload);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private UUID saveLocationWithStripe(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              UUID location =
                  locations
                      .save(
                          new Location(
                              "main",
                              "Main Street",
                              new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                              "+12125550123",
                              ZoneId.of("America/New_York"),
                              Currency.getInstance("USD"),
                              "MS-"))
                      .getId();
              LocationIntegration stripe =
                  new LocationIntegration(location, IntegrationProvider.STRIPE);
              stripe.replaceSettings(Map.of("publishableKey", "pk_test_aaaaaaaaaaaa"));
              stripe.putSecret(
                  "secretKey", encrypt(tenant, location, "secretKey", "sk_not_publishable"));
              stripe.putSecret("webhookSecret", encrypt(tenant, location, "webhookSecret", SECRET));
              stripe.enable();
              integrations.saveAndFlush(stripe);
              return location;
            }));
  }

  private String encrypt(Tenant tenant, UUID location, String name, String plain) {
    return cipher.encrypt(
        plain,
        LocationIntegrations.secretContext(
            tenant.getId(), location, IntegrationProvider.STRIPE, name));
  }
}
