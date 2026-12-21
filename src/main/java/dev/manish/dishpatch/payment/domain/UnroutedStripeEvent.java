package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A signed Stripe event that names no connected account Dishpatch knows (KAN-217). It belongs to no
 * restaurant, so it is kept outside every tenant, once per Stripe event id, and never processed.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "stripe_unrouted_events")
@GlobalEntity("names no connected account a location has, so it has no tenant yet")
public class UnroutedStripeEvent extends AuditedEntity {

  /** Which of the platform's webhook endpoints received it. */
  public enum Endpoint {
    /** Events from connected accounts. */
    CONNECT,
    /** Events of the platform's own account. */
    PLATFORM
  }

  @Column(nullable = false, updatable = false)
  private String externalEventId;

  @Column(nullable = false, updatable = false)
  private String eventType;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Endpoint endpoint;

  @Column(updatable = false)
  private String accountId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false, updatable = false)
  private Map<String, Object> payload;

  /** For Hibernate. */
  protected UnroutedStripeEvent() {}

  /**
   * Records an event.
   *
   * @param externalEventId Stripe's id for the event
   * @param eventType Stripe's event type
   * @param endpoint the endpoint that received it
   * @param accountId the connected account it names, if any
   * @param payload the event as Stripe sent it
   */
  public UnroutedStripeEvent(
      String externalEventId,
      String eventType,
      Endpoint endpoint,
      String accountId,
      Map<String, Object> payload) {
    this.externalEventId = Objects.requireNonNull(externalEventId, "externalEventId");
    this.eventType = Objects.requireNonNull(eventType, "eventType");
    this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
    this.accountId = accountId;
    this.payload = Objects.requireNonNull(payload, "payload");
  }

  /**
   * Stripe's id for the event.
   *
   * @return the id
   */
  public String getExternalEventId() {
    return externalEventId;
  }

  /**
   * Stripe's event type.
   *
   * @return the type
   */
  public String getEventType() {
    return eventType;
  }

  /**
   * The endpoint that received it.
   *
   * @return the endpoint
   */
  public Endpoint getEndpoint() {
    return endpoint;
  }

  /**
   * The connected account the event names.
   *
   * @return the account id, empty when the event names none
   */
  public Optional<String> accountId() {
    return Optional.ofNullable(accountId);
  }
}
