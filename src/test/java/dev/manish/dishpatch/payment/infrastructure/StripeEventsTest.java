package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.stripe.model.Refund;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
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
                """
                {"id":"pi_1","object":"payment_intent","amount":1250,"currency":"usd",\
                "status":"succeeded","metadata":{"orderId":"o-1"}}\
                """));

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
  void disputeEvents_readTheDisputeAtEachStage() {
    String dispute =
        """
        {"id":"dp_1","object":"dispute","payment_intent":"pi_1","charge":"ch_1","amount":4000,\
        "currency":"usd","reason":"fraudulent","status":"%s",\
        "evidence_details":{"due_by":1805212800}}\
        """;

    for (String type :
        List.of("charge.dispute.created", "charge.dispute.updated", "charge.dispute.closed")) {
      assertThat(events.read(type, payload(dispute.formatted("lost"))))
          .isEqualTo(
              new StripeEvents.Data.DisputeUpdate(
                  new ReportedDispute(
                      "dp_1",
                      "pi_1",
                      "ch_1",
                      4000,
                      Currency.getInstance("USD"),
                      "fraudulent",
                      DisputeStatus.LOST,
                      Optional.of(Instant.ofEpochSecond(1_805_212_800L)))));
    }
    assertThat(events.read("charge.dispute.created", payload(dispute.formatted("needs_response"))))
        .isInstanceOfSatisfying(
            StripeEvents.Data.DisputeUpdate.class,
            update ->
                assertThat(update.dispute().status()).isEqualTo(DisputeStatus.NEEDS_RESPONSE));
  }

  @Test
  void disputesMissingTheirChargeOrWithAnUnknownStatus_cannotBeRead() {
    assertThatThrownBy(() ->
            events.read(
                "charge.dispute.closed",
                payload(
                    """
                    {"id":"dp_1","object":"dispute","payment_intent":"pi_1","amount":4000,\
                    "currency":"usd","status":"lost"}\
                    """)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            events.read(
                "charge.dispute.closed",
                payload(
                    """
                    {"id":"dp_1","object":"dispute","payment_intent":"pi_1","charge":"ch_1",\
                    "amount":4000,"currency":"usd","status":"made_up"}\
                    """)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void refundEvents_readTheRefundAndOurId() {
    UUID refundId = UUID.randomUUID();

    assertThat(
            events.read(
                "refund.failed",
                payload(
                    """
                    {"id":"re_1","object":"refund","status":"failed","payment_intent":"pi_1",\
                    "charge":"ch_1","amount":400,"currency":"usd","failure_reason":\
                    "lost_or_stolen_card","metadata":{"refundId":"%s"}}\
                    """
                        .formatted(refundId))))
        .isEqualTo(
            new StripeEvents.Data.RefundUpdate(
                new ReportedRefund(
                    Optional.of(refundId),
                    "re_1",
                    RefundStatus.FAILED,
                    Optional.of("lost_or_stolen_card"),
                    Optional.of(
                        new ReportedRefund.Charged("pi_1", "ch_1", Money.of("4.00", "USD"))))));
  }

  @Test
  void refundEvents_readTheOrderIdFromTheMetadata() {
    UUID refundId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    StripeEvents.Data data =
        events.read(
            "refund.updated",
            payload(
                """
                {"id":"re_4","object":"refund","status":"succeeded","payment_intent":"pi_1",\
                "charge":"ch_1","amount":400,"currency":"usd",\
                "metadata":{"refundId":"%s","orderId":"%s"}}\
                """
                    .formatted(refundId, orderId)));

    assertThat(data)
        .isInstanceOfSatisfying(
            StripeEvents.Data.RefundUpdate.class,
            update -> {
              assertThat(update.refund().refundId()).contains(refundId);
              assertThat(update.orderId()).contains(orderId);
            });
  }

  @Test
  void refundsMadeElsewhere_haveNoIdOfOurs() {
    Refund elsewhere = new Refund();
    elsewhere.setId("re_2");
    elsewhere.setStatus("succeeded");
    Refund foreignMetadata = new Refund();
    foreignMetadata.setId("re_3");
    foreignMetadata.setMetadata(Map.of("refundId", "x"));
    // Our id without a payment can't be compared with our refund, so it doesn't count (KAN-334).
    Refund withoutPayment = new Refund();
    withoutPayment.setId("re_5");
    withoutPayment.setMetadata(Map.of("refundId", UUID.randomUUID().toString()));
    ReportedRefund noMetadata = StripeEvents.reported(elsewhere);
    ReportedRefund otherMetadata = StripeEvents.reported(foreignMetadata);

    assertThat(noMetadata.refundId()).isEmpty();
    assertThat(noMetadata.status()).isEqualTo(RefundStatus.SUCCEEDED);
    assertThat(otherMetadata.refundId()).isEmpty();
    assertThat(StripeEvents.reported(withoutPayment).refundId()).isEmpty();
    assertThatThrownBy(() -> StripeEvents.reported(new Refund()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void otherTypes_haveNoHandler() {
    assertThat(events.read("charge.captured", Map.of())).isEqualTo(new StripeEvents.Data.Other());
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

  @Test
  void accountUpdates_readWhatTheAccountCanDo_asOfWhenStripeCreatedTheEvent() {
    Map<String, Object> event =
        JSON.readValue(
            """
            {"id":"evt_2","object":"event","type":"account.updated","account":"acct_1",            "created":1805212800,"data":{"object":{"id":"acct_1","object":"account",            "charges_enabled":false,"payouts_enabled":true,"details_submitted":true,            "requirements":{"past_due":["external_account"],"currently_due":["tos_acceptance.date"]}}}}\
            """,
            new TypeReference<Map<String, Object>>() {});

    assertThat(events.read("account.updated", event))
        .isEqualTo(
            new StripeEvents.Data.AccountUpdate(
                "acct_1",
                new AccountStatus(
                    false, true, true, List.of("external_account", "tos_acceptance.date")),
                Instant.ofEpochSecond(1_805_212_800L)));
  }

  @Test
  void deauthorizations_nameTheEventsAccount() {
    Map<String, Object> event =
        JSON.readValue(
            """
            {"id":"evt_3","object":"event","type":"account.application.deauthorized",            "account":"acct_1","created":1805212800,            "data":{"object":{"id":"ca_1","object":"application","name":"Dishpatch"}}}\
            """,
            new TypeReference<Map<String, Object>>() {});

    assertThat(events.read("account.application.deauthorized", event))
        .isEqualTo(
            new StripeEvents.Data.AccountDisconnected(
                "acct_1", Instant.ofEpochSecond(1_805_212_800L)));
  }

  @Test
  void accountEvents_withoutTheirAccountOrTime_cannotBeRead() {
    Map<String, Object> noAccount =
        JSON.readValue(
            """
            {"id":"evt_4","object":"event","type":"account.application.deauthorized",            "created":1805212800,"data":{"object":{"id":"ca_1","object":"application"}}}\
            """,
            new TypeReference<Map<String, Object>>() {});

    assertThatThrownBy(() -> events.read("account.application.deauthorized", noAccount))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static Map<String, Object> payload(String object) {
    return JSON.readValue(
        """
        {"id":"evt_1","object":"event","type":"x","data":{"object":%s}}\
        """
            .formatted(object),
        new TypeReference<Map<String, Object>>() {});
  }

  @Test
  void chargeEvents_readThePaymentItsApplicationFeeAndBalanceTransaction() {
    assertThat(
            events.read(
                "charge.succeeded",
                payload(
                    """
                    {"id":"ch_1","object":"charge","payment_intent":"pi_1",\
                    "application_fee":"fee_1","balance_transaction":"txn_1"}\
                    """)))
        .isEqualTo(
            new StripeEvents.Data.ChargeUpdate(
                "pi_1", "ch_1", Optional.of("fee_1"), Optional.of("txn_1")));
    assertThat(
            events.read(
                "charge.updated",
                payload(
                    """
                    {"id":"ch_1","object":"charge","payment_intent":"pi_1"}\
                    """)))
        .isEqualTo(
            new StripeEvents.Data.ChargeUpdate("pi_1", "ch_1", Optional.empty(), Optional.empty()));
    assertThat(
            events.read(
                "charge.succeeded",
                payload(
                    """
                    {"id":"ch_1","object":"charge"}\
                    """)))
        .isEqualTo(new StripeEvents.Data.Other());
  }

  @Test
  void applicationFeeEvents_nameTheChargeAndTheFee() {
    assertThat(
            events.read(
                "application_fee.created",
                payload(
                    """
                    {"id":"fee_1","object":"application_fee","charge":"ch_1","amount":100}\
                    """)))
        .isEqualTo(new StripeEvents.Data.ApplicationFeeCreated("ch_1", "fee_1"));
  }

  static Stream<String> typesReadFromTheirObject() {
    return Stream.of(
            StripeEvents.PAYMENT_INTENT_EVENTS,
            StripeEvents.DISPUTE_EVENTS,
            StripeEvents.REFUND_EVENTS,
            Set.of(StripeEvents.APPLICATION_FEE_CREATED, StripeEvents.ACCOUNT_UPDATED))
        .flatMap(Set::stream)
        .sorted();
  }

  /** An event whose object lacks its fields is unreadable, never a crash that is retried. */
  @ParameterizedTest
  @MethodSource("typesReadFromTheirObject")
  void anObjectWithoutItsFields_cannotBeRead(String type) {
    String object = objectOf(type);

    for (String body : List.of("{}", "[]", "7", "\"x\"", "{\"object\":\"%s\"}".formatted(object))) {
      assertThatThrownBy(() -> events.read(type, payload(body)))
          .as(body)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  private static String objectOf(String type) {
    if (type.startsWith("payment_intent")) {
      return "payment_intent";
    }
    if (type.startsWith("charge.dispute")) {
      return "dispute";
    }
    return type.contains("refund") ? "refund" : type.substring(0, type.lastIndexOf('.'));
  }
}
