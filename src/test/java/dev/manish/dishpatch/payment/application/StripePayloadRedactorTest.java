package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.payment.infrastructure.StripeEvents;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

class StripePayloadRedactorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final StripePayloadRedactor redactor = new StripePayloadRedactor();
  private final StripeEvents events = new StripeEvents(JSON);

  /**
   * Every event type a handler acts on reads the same after redaction as before, so the allowlist
   * never drops a field a handler needs.
   */
  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "payment_intent.succeeded | {\"id\":\"pi_1\",\"object\":\"payment_intent\","
            + "\"amount\":1250,\"currency\":\"usd\",\"status\":\"succeeded\","
            + "\"receipt_email\":\"guest@example.org\",\"metadata\":{\"orderId\":\"o-1\"}}",
        "payment_intent.succeeded | {\"id\":\"pi_2\",\"object\":\"payment_intent\","
            + "\"amount\":5000,\"currency\":\"usd\",\"status\":\"succeeded\","
            + "\"metadata\":{\"giftCardPurchaseId\":\"g-1\"}}",
        "payment_intent.succeeded | {\"id\":\"pi_2\",\"object\":\"payment_intent\","
            + "\"amount\":790,\"currency\":\"usd\",\"status\":\"succeeded\","
            + "\"amount_details\":{\"tip\":{\"amount\":150}}}",
        "charge.succeeded | {\"id\":\"ch_2\",\"object\":\"charge\",\"payment_intent\":\"pi_2\","
            + "\"amount\":790,\"currency\":\"usd\",\"payment_method_details\":{"
            + "\"card_present\":{\"brand\":\"visa\",\"last4\":\"4242\",\"receipt\":{"
            + "\"application_preferred_name\":\"Visa Credit\","
            + "\"dedicated_file_name\":\"A0000000031010\","
            + "\"application_cryptogram\":\"CRYPT\"},"
            + "\"fingerprint\":\"fp_1\"}}}",
        "charge.dispute.created | {\"id\":\"dp_1\",\"object\":\"dispute\","
            + "\"payment_intent\":\"pi_1\",\"charge\":\"ch_1\",\"amount\":4000,"
            + "\"currency\":\"usd\",\"reason\":\"fraudulent\",\"status\":\"needs_response\","
            + "\"evidence_details\":{\"due_by\":1805212800}}",
        "refund.updated | {\"id\":\"re_1\",\"object\":\"refund\",\"status\":\"failed\","
            + "\"amount\":250,\"currency\":\"usd\",\"payment_intent\":\"pi_1\","
            + "\"charge\":\"ch_1\",\"failure_reason\":\"lost_or_stolen_card\","
            + "\"metadata\":{\"refundId\":\"01a2a0fa-0ae4-7d3a-b2c7-9de67dbf016e\","
            + "\"orderId\":\"01a2a0fa-0ae8-7b9b-affd-12f8b8bb67d2\"}}",
        "account.updated | {\"id\":\"acct_1\",\"object\":\"account\",\"charges_enabled\":true,"
            + "\"payouts_enabled\":false,\"details_submitted\":true,"
            + "\"email\":\"owner@example.org\",\"requirements\":{\"past_due\":[],"
            + "\"currently_due\":[\"external_account\"]}}",
        "charge.updated | {\"id\":\"ch_1\",\"object\":\"charge\",\"payment_intent\":\"pi_1\","
            + "\"amount\":4000,\"currency\":\"usd\",\"application_fee\":\"fee_1\","
            + "\"balance_transaction\":\"txn_1\",\"billing_details\":{\"name\":\"Ana\"}}",
        "application_fee.created | {\"id\":\"fee_1\",\"object\":\"application_fee\","
            + "\"charge\":\"ch_1\",\"amount\":100,\"currency\":\"usd\"}",
        "account.application.deauthorized | {\"id\":\"ca_1\",\"object\":\"application\"}"
      })
  void redact_keepsEverythingTheHandlersRead(String type, String object) {
    Map<String, Object> payload =
        JSON.readValue(
            """
            {"id":"evt_1","object":"event","type":"%s","account":"acct_1","created":1805212800,\
            "data":{"object":%s}}\
            """
                .formatted(type, object),
            new TypeReference<Map<String, Object>>() {});

    assertThat(events.read(type, redactor.redact(payload))).isEqualTo(events.read(type, payload));
  }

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
  void redact_keepsOnlyWhatReceiptSays_ofCardOnReader() {
    Map<String, Object> card =
        Map.of("brand", "visa", "last4", "4242", "fingerprint", "fp_1", "cardholder_name", "Ana");

    Map<String, Object> kept =
        redactor.redact(
            Map.of(
                "id",
                "evt_1",
                "data",
                Map.of(
                    "object",
                    Map.of("id", "ch_1", "payment_method_details", Map.of("card_present", card)))));

    assertThat(kept.toString()).contains("visa", "4242").doesNotContain("fp_1", "Ana");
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
