package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.Objects;

/**
 * A signed Stripe event that names a connected account no location has (KAN-217). It belongs to no
 * restaurant, so it is kept outside every tenant, once per Stripe event id, and never processed.
 * Only what identifies it is kept, never its payload, which can hold customer data.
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

  @Column(nullable = false, updatable = false)
  private String accountId;

  /** For Hibernate. */
  protected UnroutedStripeEvent() {}

  /**
   * Records an event.
   *
   * @param externalEventId Stripe's id for the event
   * @param eventType Stripe's event type
   * @param endpoint the endpoint that received it
   * @param accountId the connected account it names
   */
  public UnroutedStripeEvent(
      String externalEventId, String eventType, Endpoint endpoint, String accountId) {
    this.externalEventId = Objects.requireNonNull(externalEventId, "externalEventId");
    this.eventType = Objects.requireNonNull(eventType, "eventType");
    this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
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
   * @return the account id
   */
  public String getAccountId() {
    return accountId;
  }
}
