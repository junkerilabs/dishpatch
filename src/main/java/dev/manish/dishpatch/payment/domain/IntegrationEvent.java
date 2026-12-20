package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One webhook received from a provider or one call made to it (KAN-144). A received webhook keeps
 * the provider's event id, which the database keeps unique per provider, so saving a redelivered
 * webhook fails and the caller knows it was already seen. Webhooks are stored first and processed
 * later by a worker (KAN-114).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "integration_events")
public class IntegrationEvent extends TenantOwnedEntity {

  /** Error text longer than this is cut, so a huge provider message cannot fill the table. */
  static final int MAX_ERROR_LENGTH = 2000;

  /** Whether the event came in or went out. */
  public enum Direction {
    /** A webhook the provider sent. */
    INBOUND,
    /** A call the platform made. */
    OUTBOUND
  }

  /** Where the event stands. */
  public enum Status {
    /** Stored and waiting to be processed. */
    RECEIVED,
    /** Processed. */
    PROCESSED,
    /** Seen and deliberately not acted on, such as an event type nothing listens to. */
    IGNORED,
    /** Given up on after failing. */
    FAILED
  }

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private IntegrationProvider provider;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Direction direction;

  @Column(updatable = false)
  private String externalEventId;

  @Column(nullable = false, updatable = false)
  private String eventType;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false, updatable = false)
  private Map<String, Object> payload;

  private String error;

  @Column(nullable = false)
  private int attempts;

  private Instant processedAt;

  @Version private long version; // skipcq: JAVA-E1065, JAVA-W1025 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected IntegrationEvent() {}

  /**
   * Creates an event; callers use the factory methods for received and sent events.
   *
   * @param locationId the location whose account it is for
   * @param provider the provider
   * @param direction whether it was received or sent
   * @param externalEventId the provider's event id, or null for a call we made
   * @param eventType the provider's event type
   * @param payload the event body
   */
  private IntegrationEvent(
      UUID locationId,
      IntegrationProvider provider,
      Direction direction,
      String externalEventId,
      String eventType,
      Map<String, Object> payload) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.provider = Objects.requireNonNull(provider, "provider");
    this.direction = direction;
    this.externalEventId = externalEventId;
    this.eventType = Objects.requireNonNull(eventType, "eventType");
    // Provider bodies often carry null fields, which Map.copyOf refuses.
    this.payload =
        Collections.unmodifiableMap(
            new LinkedHashMap<>(Objects.requireNonNull(payload, "payload")));
    this.status = Status.RECEIVED;
  }

  /**
   * A webhook the provider sent, waiting to be processed.
   *
   * @param locationId the location whose account it is for
   * @param provider the provider
   * @param externalEventId the provider's id for the event, unique per provider
   * @param eventType the provider's event type, such as {@code payment_intent.succeeded}
   * @param payload the event as the provider sent it
   * @return the new event
   */
  public static IntegrationEvent received(
      UUID locationId,
      IntegrationProvider provider,
      String externalEventId,
      String eventType,
      Map<String, Object> payload) {
    return new IntegrationEvent(
        locationId,
        provider,
        Direction.INBOUND,
        Objects.requireNonNull(externalEventId, "externalEventId"),
        eventType,
        payload);
  }

  /**
   * A call the platform is making to the provider.
   *
   * @param locationId the location whose account it is made with
   * @param provider the provider
   * @param eventType what the call does, such as {@code refund.create}
   * @param payload what was sent, without secrets
   * @return the new event
   */
  public static IntegrationEvent sent(
      UUID locationId,
      IntegrationProvider provider,
      String eventType,
      Map<String, Object> payload) {
    return new IntegrationEvent(locationId, provider, Direction.OUTBOUND, null, eventType, payload);
  }

  /**
   * Marks the event processed.
   *
   * @param at when
   */
  public void markProcessed(Instant at) {
    finish(Status.PROCESSED, at);
  }

  /**
   * Marks the event seen and deliberately not acted on.
   *
   * @param at when
   */
  public void markIgnored(Instant at) {
    finish(Status.IGNORED, at);
  }

  /**
   * Records one failed attempt. The event stays waiting so the worker tries again.
   *
   * @param reason what went wrong
   */
  public void recordFailedAttempt(String reason) {
    attempts++;
    error = shorten(reason);
  }

  /**
   * Gives up on the event after a failure.
   *
   * @param reason what went wrong
   * @param at when
   */
  public void markFailed(String reason, Instant at) {
    recordFailedAttempt(reason);
    finish(Status.FAILED, at);
  }

  /**
   * Closes the event with its outcome; an event is closed once.
   *
   * @param finalStatus processed or failed
   * @param at when
   * @throws IllegalStateException if the event was already closed
   */
  private void finish(Status finalStatus, Instant at) {
    Objects.requireNonNull(at, "at");
    if (status != Status.RECEIVED) {
      throw new IllegalStateException("Event %s is already %s".formatted(getId(), status));
    }
    status = finalStatus;
    processedAt = at;
  }

  /**
   * Trims a failure reason to what the column holds.
   *
   * @param reason the reason, possibly null
   * @return the reason, or a placeholder when there is none
   */
  private static String shorten(String reason) {
    String text = Objects.requireNonNullElse(reason, "").strip();
    if (text.isEmpty()) {
      return "Unknown error";
    }
    return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
  }

  /**
   * The location whose account the event is for.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The provider.
   *
   * @return the provider
   */
  public IntegrationProvider getProvider() {
    return provider;
  }

  /**
   * Whether the event came in or went out.
   *
   * @return the direction
   */
  public Direction getDirection() {
    return direction;
  }

  /**
   * The provider's id for a received webhook.
   *
   * @return the id, or empty for a call made
   */
  public Optional<String> getExternalEventId() {
    return Optional.ofNullable(externalEventId);
  }

  /**
   * The provider's event type, or what a call does.
   *
   * @return the type
   */
  public String getEventType() {
    return eventType;
  }

  /**
   * Where the event stands.
   *
   * @return the status
   */
  public Status getStatus() {
    return status;
  }

  /**
   * The event as received or the call as sent.
   *
   * @return the payload
   */
  public Map<String, Object> getPayload() {
    return payload;
  }

  /**
   * The last failure.
   *
   * @return the error, or empty when nothing failed
   */
  public Optional<String> getError() {
    return Optional.ofNullable(error);
  }

  /**
   * How many attempts failed.
   *
   * @return the count
   */
  public int getAttempts() {
    return attempts;
  }

  /**
   * When the event was finished.
   *
   * @return the time, or empty while it waits
   */
  public Optional<Instant> getProcessedAt() {
    return Optional.ofNullable(processedAt);
  }
}
