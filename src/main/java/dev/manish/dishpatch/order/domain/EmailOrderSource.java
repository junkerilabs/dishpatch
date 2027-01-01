package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What happens to the order emails that a location gets from one place (KAN-444).
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "email_order_sources")
public class EmailOrderSource extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  @Enumerated(EnumType.STRING)
  private OrderChannel channel;

  @Column(nullable = false)
  @Enumerated(EnumType.STRING)
  private Mode mode;

  @Column(nullable = false)
  private Instant since;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected EmailOrderSource() {}

  /**
   * A place that was off until now.
   *
   * @param locationId the location
   * @param channel the place
   * @param now the time
   */
  public EmailOrderSource(UUID locationId, OrderChannel channel, Instant now) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.channel = Objects.requireNonNull(channel, "channel");
    this.mode = Mode.OFF;
    this.since = Objects.requireNonNull(now, "now");
  }

  /**
   * Changes what happens to its emails.
   *
   * @param wanted the mode
   * @param now the time
   */
  public void change(Mode wanted, Instant now) {
    if (mode != wanted) {
      mode = wanted;
      since = now;
    }
  }

  /**
   * The place the emails come from.
   *
   * @return the channel their orders carry
   */
  public OrderChannel getChannel() {
    return channel;
  }

  /**
   * What happens to them.
   *
   * @return the mode
   */
  public Mode getMode() {
    return mode;
  }

  /**
   * Since when.
   *
   * @return when the mode was last changed
   */
  public Instant getSince() {
    return since;
  }

  /**
   * How often it was changed.
   *
   * @return the version, from 0
   */
  public long getVersion() {
    return version;
  }

  /** What happens to the order emails from one place. */
  public enum Mode {
    /** They are not looked at. */
    OFF,
    /** They are read, and the orders only listed, to compare with how they come in today. */
    LIST_ONLY,
    /** Their orders come in like any other. */
    LIVE
  }
}
