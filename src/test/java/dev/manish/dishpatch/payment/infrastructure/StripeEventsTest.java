package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class StripeEventsTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final StripeEvents events = new StripeEvents(JSON);

  @Test
  void paymentIntentEvents_readTheIntentsLatestState() {
    StripeEvents.Data data =
        events.read(
            "payment_intent.succeeded",
            payload(
                "{\"id\":\"pi_1\",\"object\":\"payment_intent\",\"amount\":1250,"
                    + "\"currency\":\"usd\",\"status\":\"succeeded\","
                    + "\"metadata\":{\"orderId\":\"o-1\"}}"));

    assertThat(data)
        .isInstanceOfSatisfying(
            StripeEvents.Data.PaymentUpdate.class,
            update -> {
              ReportedPayment payment = update.payment();
              assertThat(payment.externalId()).isEqualTo("pi_1");
              assertThat(payment.status()).isEqualTo(PaymentStatus.SUCCEEDED);
              assertThat(payment.amountMinor()).isEqualTo(1250);
              assertThat(payment.currency().getCurrencyCode()).isEqualTo("USD");
              assertThat(payment.metadata()).containsEntry("orderId", "o-1");
            });
  }

  @Test
  void disputes_nameTheDisputedIntentAndReason() {
    assertThat(
            events.read(
                "charge.dispute.created",
                payload(
                    "{\"id\":\"dp_1\",\"object\":\"dispute\","
                        + "\"payment_intent\":\"pi_1\",\"reason\":\"fraudulent\"}")))
        .isEqualTo(new StripeEvents.Data.DisputeOpened("pi_1", "dp_1", "fraudulent"));
  }

  @Test
  void otherTypes_haveNoHandler() {
    assertThat(events.read("charge.updated", Map.of())).isEqualTo(new StripeEvents.Data.Other());
  }

  @Test
  void unreadablePayloads_areRefused() {
    assertThatThrownBy(() -> events.read("payment_intent.succeeded", Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            events.read(
                "payment_intent.succeeded", payload("{\"id\":\"dp_1\",\"object\":\"dispute\"}")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Map<String, Object> payload(String object) {
    return JSON.readValue(
        "{\"id\":\"evt_1\",\"object\":\"event\",\"type\":\"x\",\"data\":{\"object\":"
            + object
            + "}}",
        new TypeReference<Map<String, Object>>() {});
  }
}
