package dev.manish.dishpatch.payment.application;

import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.UnroutedStripeEvent;
import dev.manish.dishpatch.payment.domain.UnroutedStripeEvent.Endpoint;
import dev.manish.dishpatch.payment.infrastructure.ConnectedAccountDirectory;
import dev.manish.dishpatch.payment.infrastructure.ConnectedAccountDirectory.Owner;
import dev.manish.dishpatch.payment.infrastructure.StripePlatformProperties;
import dev.manish.dishpatch.payment.infrastructure.UnroutedStripeEventRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives the platform's two Stripe webhooks (KAN-217, ADR 0019). Stripe's SDK checks the
 * signature over the raw body with the endpoint's signing secret and a timestamp tolerance. The
 * event is then stored once under the restaurant and location whose connected account it names, and
 * its processing scheduled; the caller gets 200 straight away. A redelivered event is answered 200
 * again without being stored or processed twice. An event that names no connected account Dishpatch
 * knows is kept apart, logged and never processed.
 *
 * <p>Connect events name their account at the top, in {@code account}. The platform's own events
 * about its application fees name it on the fee, in {@code data.object.account}.
 */
@Service
public class StripeWebhooks {

  /**
   * The unique constraint that holds each Stripe event id once per restaurant; a clash is a
   * redelivery.
   */
  static final String EVENT_ID_CONSTRAINT =
      "uq_integration_events_tenant_id_provider_external_event_id";

  /** The unique constraint that holds each unrouted Stripe event id once. */
  static final String UNROUTED_EVENT_ID_CONSTRAINT = "uq_stripe_unrouted_events_external_event_id";

  /** How old a signed webhook may be, in seconds, before it counts as a replay. */
  static final long TOLERANCE_SECONDS = Webhook.DEFAULT_TOLERANCE;

  /**
   * The longest body checked (KAN-278). Stripe's events are tens of kilobytes; anything longer is
   * refused like a wrong signature, so the answer tells a caller nothing.
   */
  public static final int MAX_BODY_BYTES = 1024 * 1024;

  /** The field of a Connect event, and of an application fee, that names the connected account. */
  static final String ACCOUNT_FIELD = "account";

  private static final Logger LOG = LoggerFactory.getLogger(StripeWebhooks.class);
  private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};

  private final StripePlatformProperties platform;
  private final ConnectedAccountDirectory accounts;
  private final StripeEventInbox inbox;
  private final UnroutedStripeEventRepository unrouted;
  private final JsonMapper json;
  private final Clock clock;

  /**
   * Creates the receiver.
   *
   * @param platform the endpoints' signing secrets
   * @param accounts finds the restaurant and location of a connected account
   * @param inbox stores an event and schedules it
   * @param unrouted keeps events that name no known account
   * @param json reads the event into the stored payload
   * @param clock the time the signature's timestamp is checked against
   */
  public StripeWebhooks(
      StripePlatformProperties platform,
      ConnectedAccountDirectory accounts,
      StripeEventInbox inbox,
      UnroutedStripeEventRepository unrouted,
      JsonMapper json,
      Clock clock) {
    this.platform = platform;
    this.accounts = accounts;
    this.inbox = inbox;
    this.unrouted = unrouted;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Checks and stores one delivery to the Connect endpoint.
   *
   * @param body the raw request body, exactly as Stripe signed it
   * @param signature the {@code Stripe-Signature} header, blank when it is missing
   * @return what became of the event
   * @throws DomainException with {@link PaymentErrorCode#WEBHOOK_SIGNATURE_INVALID} when the
   *     signature does not hold or the body is not an event
   */
  public Receipt receiveConnect(byte[] body, String signature) {
    Map<String, Object> event = verified(body, signature, platform.connectWebhookSecret());
    return route(event, Endpoint.CONNECT, text(event.get(ACCOUNT_FIELD)));
  }

  /**
   * Checks and stores one delivery to the platform endpoint, which carries the platform's own
   * events, such as its application fees.
   *
   * @param body the raw request body, exactly as Stripe signed it
   * @param signature the {@code Stripe-Signature} header, blank when it is missing
   * @return what became of the event
   * @throws DomainException with {@link PaymentErrorCode#WEBHOOK_SIGNATURE_INVALID} when the
   *     signature does not hold or the body is not an event
   */
  public Receipt receivePlatform(byte[] body, String signature) {
    Map<String, Object> event = verified(body, signature, platform.webhookSecret());
    Optional<String> account =
        Optional.ofNullable(event.get("data"))
            .filter(Map.class::isInstance)
            .map(data -> ((Map<?, ?>) data).get("object"))
            .filter(Map.class::isInstance)
            .flatMap(object -> text(((Map<?, ?>) object).get(ACCOUNT_FIELD)));
    return route(event, Endpoint.PLATFORM, account);
  }

  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private Receipt route(Map<String, Object> event, Endpoint endpoint, Optional<String> account) {
    String eventId = (String) event.get("id");
    String type = (String) event.get("type");
    if (account.isEmpty()) {
      // Such an event can never belong to a restaurant, so it is only logged, never kept.
      LOG.info(
          "Ignored Stripe event {} of type {} from the {} endpoint: it names no account",
          eventId,
          type,
          endpoint);
      return Receipt.IGNORED;
    }
    Optional<Owner> owner = accounts.find(account.get());
    if (owner.isEmpty()) {
      return keepUnrouted(eventId, type, endpoint, account.get());
    }
    try (TenantContext.Scope scope = TenantContext.open(owner.get().tenantId())) {
      inbox.store(owner.get().locationId(), eventId, type, event);
      return Receipt.STORED;
    } catch (DataIntegrityViolationException failed) {
      redeliveryOrRethrow(failed, EVENT_ID_CONSTRAINT);
      LOG.info("Stripe event {} for account {} was delivered again", eventId, account.get());
      return Receipt.REDELIVERED;
    }
  }

  private Receipt keepUnrouted(String eventId, String type, Endpoint endpoint, String account) {
    try {
      unrouted.saveAndFlush(new UnroutedStripeEvent(eventId, type, endpoint, account));
    } catch (DataIntegrityViolationException failed) {
      redeliveryOrRethrow(failed, UNROUTED_EVENT_ID_CONSTRAINT);
      return Receipt.REDELIVERED;
    }
    LOG.warn(
        "Kept Stripe event {} of type {} from the {} endpoint aside: no location has account {}",
        eventId,
        type,
        endpoint,
        account);
    return Receipt.UNROUTED;
  }

  private Map<String, Object> verified(byte[] body, String signature, String secret) {
    if (signature.isBlank()) {
      throw invalidSignature();
    }
    if (body.length > MAX_BODY_BYTES) {
      LOG.warn("Refused a Stripe webhook: its body is over {} bytes", MAX_BODY_BYTES);
      throw invalidSignature();
    }
    try {
      // Stripe's own check, the one constructEvent runs, without its event parsing: the body is
      // read below, and the SDK's parser fails with a NullPointerException on an empty body.
      Webhook.Signature.verifyHeader(
          new String(body, StandardCharsets.UTF_8), signature, secret, TOLERANCE_SECONDS, clock);
    } catch (SignatureVerificationException rejected) {
      // A wrong, stale or missing signature.
      LOG.warn("Refused a Stripe webhook: {}", rejected.getMessage());
      throw invalidSignature();
    }
    Map<String, Object> event = payloadOf(body);
    // Signed, but not an event: an empty body, a signed null, or an object with no id or type.
    if (event == null
        || !(event.get("id") instanceof String)
        || !(event.get("type") instanceof String)) {
      LOG.warn("Refused a signed Stripe webhook that is not an event");
      throw invalidSignature();
    }
    return event;
  }

  private static void redeliveryOrRethrow(DataIntegrityViolationException failed, String unique) {
    // Any other integrity failure stored nothing: answer with an error so Stripe retries.
    if (!(failed.getCause() instanceof ConstraintViolationException violation
        && unique.equals(violation.getConstraintName()))) {
      throw failed;
    }
  }

  private static Optional<String> text(Object value) {
    return value instanceof String string && !string.isBlank()
        ? Optional.of(string)
        : Optional.empty();
  }

  private Map<String, Object> payloadOf(byte[] body) {
    try {
      return json.readValue(body, JSON_OBJECT);
    } catch (JacksonException unreadable) {
      throw invalidSignature();
    }
  }

  private static DomainException invalidSignature() {
    return new DomainException(
        PaymentErrorCode.WEBHOOK_SIGNATURE_INVALID, "The webhook signature could not be verified.");
  }

  /** What became of a delivered event. */
  public enum Receipt {
    /** Stored under its location and scheduled. */
    STORED,
    /** Already stored; nothing changed. */
    REDELIVERED,
    /** It names a connected account no location has, so it was kept aside and not processed. */
    UNROUTED,
    /** It names no connected account at all, so it can never be a restaurant's: only logged. */
    IGNORED
  }
}
