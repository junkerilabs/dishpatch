package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class StripePayloadRedactorTest {

  private final StripePayloadRedactor redactor = new StripePayloadRedactor();

  @Test
  void redact_keepsHandlerFields_andDropsBillingAndCardDetails() {
    Map<String, Object> payload =
        Map.of(
            "id", "evt_1",
            "type", "payment_intent.succeeded",
            "account", "acct_1",
            "data",
                Map.of(
                    "object",
                    Map.of(
                        "id",
                        "pi_1",
                        "status",
                        "succeeded",
                        "amount",
                        250,
                        "currency",
                        "usd",
                        "receipt_email",
                        "ana@example.com",
                        "shipping",
                        Map.of("name", "Ana", "address", Map.of("line1", "1 Main St")),
                        "payment_method_details",
                        Map.of(
                            "card",
                            Map.of("brand", "visa", "last4", "4242", "fingerprint", "fp_1")),
                        "metadata",
                        Map.of("orderId", "o-1", "note", "call Ana"))));

    Map<String, Object> kept = redactor.redact(payload);

    assertThat(kept).containsEntry("id", "evt_1").containsEntry("account", "acct_1");
    assertThat(kept.toString())
        .contains("pi_1")
        .doesNotContain("ana@example.com", "4242", "fingerprint", "1 Main St", "call Ana");
  }

  @Test
  void redact_withoutDataObject_keepsOnlyEventFields() {
    assertThat(redactor.redact(Map.of("id", "evt_1", "type", "ping", "secret", "x")))
        .containsOnlyKeys("id", "type");
    assertThat(redactor.redact(Map.of("id", "evt_1", "data", "not-an-object")))
        .containsOnlyKeys("id");
    assertThat(
            redactor.redact(
                Map.of(
                    "id",
                    "evt_1",
                    "data",
                    Map.of("object", Map.of("id", "pi_1", "metadata", "not-an-object")))))
        .containsEntry("data", Map.of("object", Map.of("id", "pi_1")));
  }
}
