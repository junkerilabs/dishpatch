package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.stripe.model.Refund;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
  void refundEvents_readTheRefundAndOurId() {
    UUID refundId = UUID.randomUUID();

    assertThat(
            events.read(
                "refund.failed",
                payload(
                    "{\"id\":\"re_1\",\"object\":\"refund\",\"status\":\"failed\","
                        + "\"failure_reason\":\"lost_or_stolen_card\","
                        + "\"metadata\":{\"refundId\":\""
                        + refundId
                        + "\"}}")))
        .isEqualTo(
            new StripeEvents.Data.RefundUpdate(
                new ReportedRefund(
                    Optional.of(refundId),
                    "re_1",
                    RefundStatus.FAILED,
                    Optional.of("lost_or_stolen_card"))));
  }

  @Test
  void refundsMadeElsewhere_haveNoIdOfOurs() {
    Refund elsewhere = new Refund();
    elsewhere.setId("re_2");
    elsewhere.setStatus("succeeded");
    Refund foreignMetadata = new Refund();
    foreignMetadata.setId("re_3");
    foreignMetadata.setMetadata(Map.of("refundId", "x"));
    ReportedRefund noMetadata = StripeEvents.reported(elsewhere);
    ReportedRefund otherMetadata = StripeEvents.reported(foreignMetadata);

    assertThat(noMetadata.refundId()).isEmpty();
    assertThat(noMetadata.status()).isEqualTo(RefundStatus.SUCCEEDED);
    assertThat(otherMetadata.refundId()).isEmpty();
    assertThatThrownBy(() -> StripeEvents.reported(new Refund()))
        .isInstanceOf(IllegalArgumentException.class);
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
