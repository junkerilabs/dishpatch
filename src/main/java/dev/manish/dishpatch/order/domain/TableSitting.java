package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Guests who sit at a table and have not ordered yet, or a table that stands with another one
 * (KAN-485). Once they order, the order says who sits there.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "table_sittings")
public class TableSitting extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID tableId;

  private UUID joinedTableId;

  private Integer guests;

  private String label;

  private UUID serverId;

  @Column(nullable = false)
  private Instant seatedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TableSitting() {}

  /**
   * A table that was free.
   *
   * @param locationId its location
   * @param tableId the table
   * @param seatedAt since when it is taken
   */
  public TableSitting(UUID locationId, UUID tableId, Instant seatedAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.tableId = Objects.requireNonNull(tableId, "tableId");
    this.seatedAt = Objects.requireNonNull(seatedAt, "seatedAt");
  }

  /**
   * Says who sits there.
   *
   * @param party the guests
   */
  public void seat(Party party) {
    joinedTableId = null;
    guests = party.guests().orElse(null);
    label = party.label().orElse(null);
    serverId = party.serverId().orElse(null);
  }

  /**
   * Puts the table beside another one, whose guests sit at both.
   *
   * @param other the other table
   */
  public void join(UUID other) {
    joinedTableId = Objects.requireNonNull(other, "other");
    guests = null;
    label = null;
    serverId = null;
  }

  /**
   * The table.
   *
   * @return its id
   */
  public UUID getTableId() {
    return tableId;
  }

  /**
   * The table it stands with.
   *
   * @return that table, or empty for one that stands alone
   */
  public Optional<UUID> getJoinedTableId() {
    return Optional.ofNullable(joinedTableId);
  }

  /**
   * Who sits there.
   *
   * @return the guests; nothing is known of those of a table that stands with another one
   */
  public Party getParty() {
    return new Party(
        Optional.ofNullable(guests), Optional.ofNullable(label), Optional.ofNullable(serverId));
  }

  /**
   * Since when the guests are there.
   *
   * @return the time
   */
  public Instant getSeatedAt() {
    return seatedAt;
  }

  /**
   * Guests at a table.
   *
   * @param guests how many they are, or empty when staff did not say
   * @param label a name, or empty
   * @param serverId who serves them, or empty
   */
  public record Party(Optional<Integer> guests, Optional<String> label, Optional<UUID> serverId) {

    /** The longest name. */
    public static final int LABEL_MAX = NewOrder.MAX_LABEL;

    /**
     * Checks the parts.
     *
     * @throws IllegalArgumentException if there are less than one or more than 999 guests, or the
     *     name is too long
     */
    public Party {
      label = label.map(String::strip).filter(text -> !text.isEmpty());
      if (guests.filter(count -> count < 1 || count > Seating.GUESTS_MAX).isPresent()
          || label.filter(text -> text.length() > LABEL_MAX).isPresent()) {
        throw new IllegalArgumentException("Too many guests, none, or too long a name");
      }
    }
  }
}
