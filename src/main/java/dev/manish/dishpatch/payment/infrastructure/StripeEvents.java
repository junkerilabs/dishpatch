package dev.manish.dishpatch.payment.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.stripe.exception.EventDataObjectDeserializationException;
import com.stripe.model.Account;
import com.stripe.model.ApplicationFee;
import com.stripe.model.Charge;
import com.stripe.model.Dispute;
import com.stripe.model.Event;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Refund;
import com.stripe.model.StripeObject;
import com.stripe.net.ApiResource;
import dev.manish.dishpatch.payment.domain.CardOnReader;
import dev.manish.dishpatch.payment.domain.DisputeStatus;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.domain.PaymentVerification;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.domain.ReportedDispute;
import dev.manish.dishpatch.payment.domain.ReportedPayment;
import dev.manish.dishpatch.payment.domain.ReportedRefund;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads a stored Stripe event with the SDK's own models (KAN-115), so the handlers see only what
 * they act on: a PaymentIntent's, a refund's or a dispute's latest state.
 */
@Component
public class StripeEvents {

  /** The PaymentIntent events that report a new state of a payment. */
  static final Set<String> PAYMENT_INTENT_EVENTS =
      Set.of(
          "payment_intent.succeeded",
          "payment_intent.payment_failed",
          "payment_intent.canceled",
          "payment_intent.processing",
          "payment_intent.requires_action",
          "payment_intent.amount_capturable_updated");

  /** The events that report a dispute's new stage, from opening to its outcome (KAN-223). */
  static final Set<String> DISPUTE_EVENTS =
      Set.of("charge.dispute.created", "charge.dispute.updated", "charge.dispute.closed");

  /** The events that report a refund's new state (KAN-118). */
  static final Set<String> REFUND_EVENTS =
      Set.of("refund.created", "refund.updated", "refund.failed", "charge.refund.updated");

  /** The events that report a charge, with the application fee Stripe created for it (KAN-222). */
  static final Set<String> CHARGE_EVENTS = Set.of("charge.succeeded", "charge.updated");

  /** Stripe took Dishpatch's application fee from a charge, on the platform account (KAN-225). */
  static final String APPLICATION_FEE_CREATED = "application_fee.created";

  /** Stripe changed what a connected account can do (KAN-219). */
  static final String ACCOUNT_UPDATED = "account.updated";

  /** The restaurant disconnected its account from Dishpatch (KAN-219). */
  static final String ACCOUNT_DEAUTHORIZED = "account.application.deauthorized";

  private final JsonMapper json;

  /**
   * Creates the reader.
   *
   * @param json writes the stored payload back to the JSON Stripe sent
   */
  public StripeEvents(JsonMapper json) {
    this.json = json;
  }

  /**
   * What a stored event says, for the handlers.
   *
   * @param eventType the event's type, such as {@code payment_intent.succeeded}
   * @param payload the event as stored
   * @return what it reports, or {@link Data.Other} for a type with no handler
   * @throws IllegalArgumentException when a handled event's payload cannot be read
   */
  public Data read(String eventType, Map<String, Object> payload) {
    if (PAYMENT_INTENT_EVENTS.contains(eventType)) {
      return new Data.PaymentUpdate(
          StripePaymentIntents.reported(object(payload, PaymentIntent.class)));
    }
    if (DISPUTE_EVENTS.contains(eventType)) {
      return new Data.DisputeUpdate(reported(object(payload, Dispute.class)));
    }
    if (REFUND_EVENTS.contains(eventType)) {
      Refund refund = object(payload, Refund.class);
      return new Data.RefundUpdate(reported(refund), orderId(refund));
    }
    if (CHARGE_EVENTS.contains(eventType)) {
      Charge charge = object(payload, Charge.class);
      if (charge.getPaymentIntent() == null) {
        return new Data.Other();
      }
      return new Data.ChargeUpdate(
          charge.getPaymentIntent(),
          required(charge.getId(), "charge id"),
          Optional.ofNullable(charge.getApplicationFee()),
          Optional.ofNullable(charge.getBalanceTransaction()),
          StripeCards.onReader(charge));
    }
    if (APPLICATION_FEE_CREATED.equals(eventType)) {
      ApplicationFee fee = object(payload, ApplicationFee.class);
      return new Data.ApplicationFeeCreated(
          required(fee.getCharge(), "charge"), required(fee.getId(), "application fee id"));
    }
    if (ACCOUNT_UPDATED.equals(eventType)) {
      Event event = event(payload);
      Account account = dataObject(event, Account.class);
      return new Data.AccountUpdate(
          required(account.getId(), "account id"),
          StripeConnectAccounts.status(account),
          created(event));
    }
    if (ACCOUNT_DEAUTHORIZED.equals(eventType)) {
      Event event = event(payload);
      return new Data.AccountDisconnected(required(event.getAccount(), "account"), created(event));
    }
    return new Data.Other();
  }

  /**
   * What Stripe says about a refund. Our refund's id in its metadata counts only beside the payment
   * and amount, which every refund of ours carries, so they can be compared with ours (KAN-334).
   *
   * @param refund Stripe's refund
   * @return the report
   * @throws IllegalArgumentException when the refund has no id
   */
  public static ReportedRefund reported(Refund refund) {
    if (refund.getId() == null) {
      throw new IllegalArgumentException("The Stripe refund has no id");
    }
    Optional<ReportedRefund.Charged> charged = charged(refund);
    Optional<UUID> refundId =
        Optional.ofNullable(refund.getMetadata())
            .filter(metadata -> charged.isPresent())
            .map(metadata -> metadata.get(StripeRefunds.REFUND_ID))
            .flatMap(StripeEvents::uuid);
    return new ReportedRefund(
        refundId,
        refund.getId(),
        RefundStatus.fromStripe(refund.getStatus()),
        Optional.ofNullable(refund.getFailureReason()),
        charged);
  }

  /**
   * What Stripe says about a dispute.
   *
   * @param dispute Stripe's dispute
   * @return the report
   * @throws IllegalArgumentException when a field the report needs is missing
   */
  static ReportedDispute reported(Dispute dispute) {
    return new ReportedDispute(
        required(dispute.getId(), "dispute id"),
        required(dispute.getPaymentIntent(), "payment_intent"),
        required(dispute.getCharge(), "charge"),
        required(dispute.getAmount(), "amount"),
        Currency.getInstance(required(dispute.getCurrency(), "currency").toUpperCase(Locale.ROOT)),
        Objects.toString(dispute.getReason(), "unknown"),
        DisputeStatus.fromStripe(dispute.getStatus()),
        Optional.ofNullable(dispute.getEvidenceDetails())
            .map(Dispute.EvidenceDetails::getDueBy)
            .map(Instant::ofEpochSecond));
  }

  private static Optional<ReportedRefund.Charged> charged(Refund refund) {
    if (refund.getPaymentIntent() == null
        || refund.getCharge() == null
        || refund.getAmount() == null
        || refund.getCurrency() == null) {
      return Optional.empty();
    }
    Currency currency = Currency.getInstance(refund.getCurrency().toUpperCase(Locale.ROOT));
    return Optional.of(
        new ReportedRefund.Charged(
            refund.getPaymentIntent(),
            refund.getCharge(),
            new Money(
                BigDecimal.valueOf(refund.getAmount(), currency.getDefaultFractionDigits()),
                currency)));
  }

  /** The order id this application put in the refund's metadata, if it is there and readable. */
  private static Optional<UUID> orderId(Refund refund) {
    return Optional.ofNullable(refund.getMetadata())
        .map(metadata -> metadata.get(PaymentVerification.ORDER_ID))
        .flatMap(StripeEvents::uuid);
  }

  private static Optional<UUID> uuid(String text) {
    try {
      return Optional.of(UUID.fromString(text));
    } catch (IllegalArgumentException notOurs) {
      return Optional.empty();
    }
  }

  private <T extends StripeObject> T object(Map<String, Object> payload, Class<T> type) {
    return dataObject(event(payload), type);
  }

  private Event event(Map<String, Object> payload) {
    try {
      Event event = ApiResource.GSON.fromJson(json.writeValueAsString(payload), Event.class);
      if (event == null || event.getData() == null) {
        throw new IllegalArgumentException("The stored Stripe event has no data");
      }
      return event;
    } catch (JsonParseException e) {
      throw new IllegalArgumentException("The stored Stripe event cannot be read", e);
    }
  }

  private static <T extends StripeObject> T dataObject(Event event, Class<T> type) {
    // The SDK fails with a NullPointerException, not a parse error, on an object with no type.
    JsonObject raw =
        ApiResource.GSON.fromJson(event.getDataObjectDeserializer().getRawJson(), JsonObject.class);
    if (raw == null || !(raw.get("object") instanceof JsonPrimitive)) {
      throw new IllegalArgumentException("The stored Stripe event's object has no type");
    }
    try {
      StripeObject object = event.getDataObjectDeserializer().deserializeUnsafe();
      if (!type.isInstance(object)) {
        throw new IllegalArgumentException(
            "Expected a %s in the event, got %s"
                .formatted(type.getSimpleName(), object.getClass()));
      }
      return type.cast(object);
    } catch (EventDataObjectDeserializationException | JsonParseException e) {
      throw new IllegalArgumentException("The stored Stripe event cannot be read", e);
    }
  }

  private static Instant created(Event event) {
    return Instant.ofEpochSecond(required(event.getCreated(), "created"));
  }

  private static <T> T required(T value, String field) {
    if (value == null) {
      throw new IllegalArgumentException("The stored Stripe event has no %s".formatted(field));
    }
    return value;
  }

  /** What a stored event reports. */
  public sealed interface Data {

    /**
     * A PaymentIntent's latest state.
     *
     * @param payment the report
     */
    record PaymentUpdate(ReportedPayment payment) implements Data {}

    /**
     * A dispute's latest stage (KAN-223).
     *
     * @param dispute the report
     */
    record DisputeUpdate(ReportedDispute dispute) implements Data {}

    /**
     * A refund's latest state.
     *
     * @param refund the report
     * @param orderId the order this application named in the refund's metadata, if any
     */
    record RefundUpdate(ReportedRefund refund, Optional<UUID> orderId) implements Data {

      /**
       * A refund report with no order id in its metadata.
       *
       * @param refund the report
       */
      public RefundUpdate(ReportedRefund refund) {
        this(refund, Optional.empty());
      }
    }

    /**
     * What a connected account can do now (KAN-219).
     *
     * @param accountId Stripe's id for the account
     * @param status what Stripe reports
     * @param asOf when Stripe created the event, so an older report never undoes a newer one
     */
    record AccountUpdate(String accountId, AccountStatus status, Instant asOf) implements Data {}

    /**
     * The restaurant disconnected its account from Dishpatch (KAN-219).
     *
     * @param accountId Stripe's id for the account
     * @param at when Stripe created the event
     */
    record AccountDisconnected(String accountId, Instant at) implements Data {}

    /**
     * A charge of a PaymentIntent, with the application fee Stripe created for it (KAN-222) and its
     * balance transaction once Stripe has one (KAN-225).
     *
     * @param paymentIntentId the PaymentIntent the charge belongs to
     * @param chargeId Stripe's id for the charge
     * @param applicationFeeId Stripe's id for the application fee, or empty when it has none
     * @param balanceTransactionId the charge's balance transaction, or empty while Stripe has none
     * @param cardOnReader the card, when the guest held it to a reader (KAN-374), or empty
     */
    record ChargeUpdate(
        String paymentIntentId,
        String chargeId,
        Optional<String> applicationFeeId,
        Optional<String> balanceTransactionId,
        Optional<CardOnReader> cardOnReader)
        implements Data {

      /**
       * A charge of a card that was entered online.
       *
       * @param paymentIntentId the PaymentIntent it belongs to
       * @param chargeId the charge
       * @param applicationFeeId the application fee, once taken
       * @param balanceTransactionId the balance transaction, once known
       */
      public ChargeUpdate(
          String paymentIntentId,
          String chargeId,
          Optional<String> applicationFeeId,
          Optional<String> balanceTransactionId) {
        this(paymentIntentId, chargeId, applicationFeeId, balanceTransactionId, Optional.empty());
      }
    }

    /**
     * Stripe took Dishpatch's application fee from a charge (KAN-225).
     *
     * @param chargeId the charge, on the connected account
     * @param applicationFeeId Stripe's id for the fee
     */
    record ApplicationFeeCreated(String chargeId, String applicationFeeId) implements Data {}

    /** An event type with no handler. */
    record Other() implements Data {}
  }
}
