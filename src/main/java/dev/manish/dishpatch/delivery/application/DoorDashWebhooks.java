package dev.manish.dishpatch.delivery.application;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.manish.dishpatch.delivery.domain.Delivery;
import dev.manish.dishpatch.delivery.domain.DeliveryErrorCode;
import dev.manish.dishpatch.delivery.domain.DeliveryEvent;
import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.location.LocationIntegrations;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives DoorDash's webhooks for one location (KAN-151). DoorDash does not sign them: it sends
 * the {@code Authorization} value the restaurant entered in its Developer Portal, which is compared
 * with the location's saved one. An event is then stored once and the delivery's update scheduled;
 * DoorDash gets its answer straight away.
 */
@Service
public class DoorDashWebhooks {

  /** The longest body read. DoorDash's events are a few kilobytes. */
  public static final int MAX_BODY_BYTES = 256 * 1024;

  /** The unique constraint that holds each event once; a clash is a repeat. */
  static final String EVENT_CONSTRAINT =
      "uq_delivery_events_tenant_id_delivery_id_name_occurred_at";

  private static final Pattern EVENT_NAME = Pattern.compile("[A-Za-z_]{1,100}");

  private static final Logger LOG = LoggerFactory.getLogger(DoorDashWebhooks.class);

  private final LocationIntegrations integrations;
  private final DeliveryRecords records;
  private final DeliveryEventInbox inbox;
  private final JsonMapper json;

  /**
   * Creates the receiver.
   *
   * @param integrations reads the location's saved value
   * @param records finds the delivery an event is about
   * @param inbox stores an event and schedules the update
   * @param json reads the event
   */
  DoorDashWebhooks(
      LocationIntegrations integrations,
      DeliveryRecords records,
      DeliveryEventInbox inbox,
      JsonMapper json) {
    this.integrations = integrations;
    this.records = records;
    this.inbox = inbox;
    this.json = json;
  }

  /**
   * Checks and stores one webhook.
   *
   * @param locationId the location in the webhook's address
   * @param authorization the {@code Authorization} header, blank when it is missing
   * @param body the body
   * @return what became of it
   * @throws DomainException with {@link DeliveryErrorCode#DELIVERY_WEBHOOK_REFUSED} when the
   *     location has not connected DoorDash, the value is not the saved one or the body is too long
   */
  // The scope variable is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public Receipt receive(UUID locationId, String authorization, byte[] body) {
    // Before anything is looked up, so a call that cannot be DoorDash's costs no database work.
    if (authorization.isBlank() || body.length > MAX_BODY_BYTES) {
      throw refused();
    }
    UUID tenantId =
        integrations
            .tenantOf(locationId, IntegrationProvider.DOORDASH)
            .orElseThrow(DoorDashWebhooks::refused);
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      if (!isAuthentic(locationId, authorization)) {
        throw refused();
      }
      return take(locationId, body);
    }
  }

  private boolean isAuthentic(UUID locationId, String authorization) {
    return integrations
        .credentials(locationId, IntegrationProvider.DOORDASH)
        .map(saved -> saved.secret(IntegrationProvider.Fields.WEBHOOK_AUTHORIZATION_FIELD))
        .filter(expected ->
            MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                authorization.getBytes(StandardCharsets.UTF_8)))
        .isPresent();
  }

  private Receipt take(UUID locationId, byte[] body) {
    Optional<Webhook> read = read(body);
    if (read.isEmpty()) {
      LOG.warn("Ignored a DoorDash webhook that is not a delivery event");
      return Receipt.IGNORED;
    }
    Webhook webhook = read.get();
    Optional<Delivery> delivery =
        deliveryId(webhook.externalDeliveryId())
            .flatMap(records::byId)
            .filter(found -> found.getLocationId().equals(locationId));
    if (delivery.isEmpty()) {
      // The restaurant's account also makes deliveries that were not booked here.
      LOG.info("Ignored DoorDash event {}: no such delivery here", webhook.eventName());
      return Receipt.IGNORED;
    }
    try {
      inbox.store(
          new DeliveryEvent(delivery.get().getId(), webhook.eventName(), webhook.createdAt()));
      return Receipt.STORED;
    } catch (DataIntegrityViolationException failed) {
      if (!UniqueConstraints.violates(failed, EVENT_CONSTRAINT)) {
        throw failed;
      }
      return Receipt.REPEATED;
    }
  }

  private Optional<Webhook> read(byte[] body) {
    try {
      return Optional.ofNullable(json.readValue(body, Webhook.class))
          .filter(webhook ->
              webhook.createdAt() != null
                  && webhook.eventName() != null
                  && EVENT_NAME.matcher(webhook.eventName()).matches());
    } catch (JacksonException notAnEvent) {
      return Optional.empty();
    }
  }

  private static Optional<UUID> deliveryId(String externalId) {
    try {
      return Optional.ofNullable(externalId).map(UUID::fromString);
    } catch (IllegalArgumentException notOurs) {
      return Optional.empty();
    }
  }

  private static DomainException refused() {
    return new DomainException(
        DeliveryErrorCode.DELIVERY_WEBHOOK_REFUSED, "This webhook is not accepted");
  }

  /** What became of a webhook. */
  public enum Receipt {
    /** Stored, and the delivery's update scheduled. */
    STORED,
    /** Stored before, so nothing was done again. */
    REPEATED,
    /** Not about a delivery booked here. */
    IGNORED
  }

  /**
   * The parts of an event that are used.
   *
   * @param externalDeliveryId our id for the delivery
   * @param eventName what happened, such as {@code DASHER_PICKED_UP}
   * @param createdAt when DoorDash made the event
   */
  @JsonNaming(SnakeCaseStrategy.class)
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Webhook(String externalDeliveryId, String eventName, Instant createdAt) {}
}
