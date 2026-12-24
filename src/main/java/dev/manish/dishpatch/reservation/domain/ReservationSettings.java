package dev.manish.dishpatch.reservation.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.OptimisticLock;

/**
 * When a location takes reservations and what it accepts (KAN-299). A location without a row has
 * {@link BookingRules#DEFAULT} and no hours.
 */
@Entity
@Table(name = "reservation_settings")
public class ReservationSettings extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Embedded private BookingRules rules = BookingRules.DEFAULT;

  @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
  @JoinColumn(name = "settings_id", nullable = false, updatable = false)
  // Hours live in their own table, so without this a change to the hours alone would not raise
  // the version that If-Match checks.
  @OptimisticLock(excluded = false)
  private List<SeatingHoursRow> hours = new ArrayList<>();

  @Column(nullable = false)
  private boolean bookingEmails = true;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ReservationSettings() {}

  /**
   * A location's settings, with reservations still off.
   *
   * @param locationId the location
   */
  public ReservationSettings(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Replaces the rules and the whole week.
   *
   * @param newRules what the location accepts
   * @param week when it seats booked parties; a day with none takes no reservations
   * @param emails whether the location is emailed when a guest books or cancels online
   */
  public void change(BookingRules newRules, Collection<SeatingHours> week, boolean emails) {
    this.bookingEmails = emails;
    this.rules = Objects.requireNonNull(newRules, "newRules");
    // Unchanged rows stay: Hibernate inserts before it deletes, so replacing a row with an equal
    // one would break the unique constraint.
    Set<SeatingHours> added = new HashSet<>(week);
    hours.removeIf(row -> !added.remove(row.hours()));
    added.stream().map(SeatingHoursRow::new).forEach(hours::add);
  }

  /**
   * What the location accepts.
   *
   * @return the rules
   */
  public BookingRules getRules() {
    return rules;
  }

  /**
   * Whether the location is emailed when a guest books or cancels online.
   *
   * @return true unless it turned these emails off
   */
  public boolean sendsBookingEmails() {
    return bookingEmails;
  }

  /**
   * When the location seats booked parties.
   *
   * @return the week in order, Monday first
   */
  public List<SeatingHours> getHours() {
    return hours.stream()
        .map(SeatingHoursRow::hours)
        .sorted(Comparator.comparing(SeatingHours::day).thenComparing(SeatingHours::firstSeatingAt))
        .toList();
  }

  /**
   * The version, for a conditional change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
