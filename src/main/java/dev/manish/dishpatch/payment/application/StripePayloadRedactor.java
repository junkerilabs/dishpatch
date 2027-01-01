package dev.manish.dishpatch.payment.application;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Keeps only the fields of a Stripe webhook the handlers read, before it is stored (KAN-260). The
 * full payload carries billing names, emails, addresses and card brand, last four and fingerprint;
 * none of that is needed to settle a payment, dispute or refund, so it is dropped at the door
 * rather than retained. Only of a card that a guest held to a reader at the till are the brand and
 * the last four digits kept (KAN-374): they are on the guest's receipt. An allowlist, not a
 * denylist: a field Stripe adds later is dropped until a handler needs it.
 */
@Component
public class StripePayloadRedactor {

  /** Event fields kept: identity, type, timing and the connected account it belongs to. */
  private static final Set<String> EVENT_FIELDS =
      Set.of("id", "object", "type", "created", "livemode", "account");

  /**
   * Fields of the reported object the payment, dispute, refund and connected account handlers read.
   * A handler that reads a new field adds it here; StripePayloadRedactorTest reads every handled
   * event type before and after redaction and fails if anything a handler reads is dropped.
   */
  private static final Set<String> OBJECT_FIELDS =
      Set.of(
          "id",
          "object",
          "status",
          "amount",
          "amount_received",
          "amount_capturable",
          "amount_details",
          "amount_refunded",
          "application_fee",
          "application_fee_amount",
          "balance_transaction",
          "currency",
          "payment_intent",
          "charge",
          "failure_reason",
          "reason",
          "evidence_details",
          "charges_enabled",
          "payouts_enabled",
          "details_submitted",
          "requirements",
          "created",
          "livemode");

  /** What a receipt says of a card that was held to a reader. */
  private static final Set<String> CARD_FIELDS = Set.of("brand", "last4");

  private static final String RECEIPT = "receipt";

  /** The fields that the card networks require on a receipt for a chip. */
  private static final Set<String> RECEIPT_FIELDS =
      Set.of("application_preferred_name", "dedicated_file_name");

  /** Metadata this application attached itself; anything else in metadata is dropped. */
  private static final Set<String> METADATA_FIELDS =
      Set.of("tenantId", "orderId", "giftCardPurchaseId", "locationId", "refundId");

  /**
   * Reduces a webhook payload to the fields the handlers read.
   *
   * @param payload the event as Stripe sent it
   * @return the payload to store, with no billing or card details
   */
  public Map<String, Object> redact(Map<String, Object> payload) {
    Map<String, Object> kept = new LinkedHashMap<>();
    EVENT_FIELDS.forEach(field -> {
      if (payload.containsKey(field)) {
        kept.put(field, payload.get(field));
      }
    });
    if (payload.get("data") instanceof Map<?, ?> data
        && data.get("object") instanceof Map<?, ?> object) {
      Map<String, Object> keptObject = new LinkedHashMap<>();
      OBJECT_FIELDS.forEach(field -> {
        if (object.containsKey(field)) {
          keptObject.put(field, object.get(field));
        }
      });
      if (object.get("metadata") instanceof Map<?, ?> metadata) {
        Map<String, Object> keptMetadata = new LinkedHashMap<>();
        METADATA_FIELDS.forEach(field -> {
          if (metadata.containsKey(field)) {
            keptMetadata.put(field, metadata.get(field));
          }
        });
        keptObject.put("metadata", keptMetadata);
      }
      cardOnReader(object)
          .ifPresent(
              card -> keptObject.put("payment_method_details", Map.of("card_present", card)));
      kept.put("data", Map.of("object", keptObject));
    }
    return kept;
  }

  private static Optional<Map<String, Object>> cardOnReader(Map<?, ?> object) {
    if (!(object.get("payment_method_details") instanceof Map<?, ?> details)
        || !(details.get("card_present") instanceof Map<?, ?> card)) {
      return Optional.empty();
    }
    Map<String, Object> kept = only(CARD_FIELDS, card);
    if (card.get(RECEIPT) instanceof Map<?, ?> receipt) {
      kept.put(RECEIPT, only(RECEIPT_FIELDS, receipt));
    }
    return Optional.of(kept);
  }

  private static Map<String, Object> only(Set<String> fields, Map<?, ?> from) {
    Map<String, Object> kept = new LinkedHashMap<>();
    fields.forEach(field -> {
      if (from.containsKey(field)) {
        kept.put(field, from.get(field));
      }
    });
    return kept;
  }
}
