package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/** How a location counts a week. One without a row goes by {@link WeekRules#DEFAULT}. */
@Entity
@Table(name = "time_clock_settings")
public class TimeClockSettings extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Embedded private WeekRules rules = WeekRules.DEFAULT;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected TimeClockSettings() {}

  /**
   * A location's settings.
   *
   * @param locationId the location
   */
  public TimeClockSettings(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Replaces the rules.
   *
   * @param newRules the new ones
   */
  public void change(WeekRules newRules) {
    rules = Objects.requireNonNull(newRules, "newRules");
  }

  /**
   * How the location counts.
   *
   * @return the rules
   */
  public WeekRules getRules() {
    return rules;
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
