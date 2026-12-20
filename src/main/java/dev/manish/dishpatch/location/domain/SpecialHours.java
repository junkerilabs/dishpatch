package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Hours for one date that replace a location's weekly hours on that date, such as a holiday closure
 * or shorter hours. Kept apart from {@link Location} because the dates pile up over time and only
 * the coming ones are read.
 */
@Entity
@Table(name = "location_special_hours")
public class SpecialHours extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(name = "on_date", nullable = false, updatable = false)
  private LocalDate date;

  private LocalTime opensAt;

  private LocalTime closesAt;

  private String note;

  /** For Hibernate, which creates instances when it loads rows. */
  protected SpecialHours() {}

  /** Builds a row through {@link #closed} or {@link #open}, which check the times. */
  private SpecialHours(
      UUID locationId, LocalDate date, LocalTime opensAt, LocalTime closesAt, String note) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.date = Objects.requireNonNull(date, "date");
    this.opensAt = opensAt;
    this.closesAt = closesAt;
    this.note = note;
  }

  /**
   * The location is closed all day on a date.
   *
   * @param locationId the location
   * @param date the local date
   * @param note why, for customers, or null
   * @return the closure
   */
  public static SpecialHours closed(UUID locationId, LocalDate date, String note) {
    return new SpecialHours(locationId, date, null, null, note);
  }

  /**
   * The location opens at other times on a date. The times follow the rules of {@link
   * OpeningWindow}.
   *
   * @param locationId the location
   * @param date the local date
   * @param opensAt the local time it opens
   * @param closesAt the local time it closes
   * @param note why, for customers, or null
   * @return the special hours
   */
  public static SpecialHours open(
      UUID locationId, LocalDate date, LocalTime opensAt, LocalTime closesAt, String note) {
    OpeningWindow checked = new OpeningWindow(date.getDayOfWeek(), opensAt, closesAt);
    return new SpecialHours(locationId, date, checked.opensAt(), checked.closesAt(), note);
  }

  /**
   * The location these hours belong to.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The date the hours apply to.
   *
   * @return the local date in the location's time zone
   */
  public LocalDate getDate() {
    return date;
  }

  /**
   * The window the location opens on that date.
   *
   * @return the window, or empty when the location is closed all day
   */
  public Optional<OpeningWindow> window() {
    return opensAt == null
        ? Optional.empty()
        : Optional.of(new OpeningWindow(date.getDayOfWeek(), opensAt, closesAt));
  }

  /**
   * The reason shown to customers.
   *
   * @return the note, or empty when there is none
   */
  public Optional<String> getNote() {
    return Optional.ofNullable(note);
  }
}
