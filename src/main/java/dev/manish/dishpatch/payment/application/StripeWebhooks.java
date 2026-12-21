package dev.manish.dishpatch.payment.application;

import com.google.gson.JsonParseException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.net.Webhook;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives one location's Stripe webhooks (KAN-114). Stripe's SDK checks the signature over the raw
 * body with the location's webhook secret and a timestamp tolerance; the event is then stored once
 * and its processing scheduled, and the caller gets 200 straight away. A redelivered event is
 * answered 200 again without being stored or processed twice.
 */
@Service
public class StripeWebhooks {

  /** The Stripe secret that signs a location's webhooks. */
  static final String WEBHOOK_SECRET = "webhookSecret";

  /** The unique constraint that holds each Stripe event id once; a clash is a redelivery. */
  static final String EVENT_ID_CONSTRAINT = "uq_integration_events_provider_external_event_id";

  /** How old a signed webhook may be, in seconds, before it counts as a replay. */
  static final long TOLERANCE_SECONDS = Webhook.DEFAULT_TOLERANCE;

  private static final Logger LOG = LoggerFactory.getLogger(StripeWebhooks.class);
  private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};

  private final LocationIntegrations integrations;
  private final StripeEventInbox inbox;
  private final JsonMapper json;
  private final Clock clock;

  /**
   * Creates the receiver.
   *
   * @param integrations finds the location's tenant and webhook secret
   * @param inbox stores the event and schedules it
   * @param json reads the event into the stored payload
   * @param clock the time the signature's timestamp is checked against
   */
  public StripeWebhooks(
      LocationIntegrations integrations, StripeEventInbox inbox, JsonMapper json, Clock clock) {
    this.integrations = integrations;
    this.inbox = inbox;
    this.json = json;
    this.clock = clock;
  }

  /**
   * Checks and stores one webhook delivery.
   *
   * @param locationId the location the webhook endpoint belongs to
   * @param body the raw request body, exactly as Stripe signed it
   * @param signature the {@code Stripe-Signature} header, or null when it is missing
   * @return true when the event was stored now; false for a redelivery of a stored event
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location,
   *     {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when the location has no webhook secret,
   *     or {@link PaymentErrorCode#WEBHOOK_SIGNATURE_INVALID} when the signature does not hold
   */
  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public boolean receive(UUID locationId, byte[] body, String signature) {
    UUID tenantId =
        integrations
            .tenantOf(locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location."));
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      String payload = new String(body, StandardCharsets.UTF_8);
      Event event = verified(locationId, payload, signature);
      try {
        inbox.store(locationId, event.getId(), event.getType(), payloadOf(body));
        return true;
      } catch (DataIntegrityViolationException failed) {
        if (!isRedelivery(failed)) {
          // Any other integrity failure stored nothing: answer with an error so Stripe retries.
          throw failed;
        }
        LOG.info("Stripe event {} for location {} was delivered again", event.getId(), locationId);
        return false;
      }
    }
  }

  private Event verified(UUID locationId, String payload, String signature) {
    if (signature == null || signature.isBlank()) {
      throw invalidSignature();
    }
    IntegrationCredentials credentials =
        integrations
            .credentials(locationId, IntegrationProvider.STRIPE)
            .orElseThrow(() ->
                new DomainException(
                    PaymentErrorCode.PAYMENTS_NOT_CONFIGURED,
                    "This location has not set up card payments yet."));
    String secret = credentials.secrets().get(WEBHOOK_SECRET);
    if (secret == null) {
      throw new DomainException(
          PaymentErrorCode.PAYMENTS_NOT_CONFIGURED,
          "This location has not saved its Stripe webhook secret yet.");
    }
    try {
      return Webhook.constructEvent(payload, signature, secret, TOLERANCE_SECONDS, clock);
    } catch (SignatureVerificationException | JsonParseException rejected) {
      // A wrong or stale signature, or a signed body Stripe's parser cannot read.
      LOG.warn("Refused a Stripe webhook for location {}: {}", locationId, rejected.getMessage());
      throw invalidSignature();
    }
  }

  private static boolean isRedelivery(DataIntegrityViolationException failed) {
    return failed.getCause() instanceof ConstraintViolationException violation
        && EVENT_ID_CONSTRAINT.equals(violation.getConstraintName());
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
}
