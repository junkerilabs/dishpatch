package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Whether a location serves guests at tables (KAN-485). Its version stands for the whole setup, the
 * tables and courses included, so every change goes through {@link #change}.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "dining_setups")
public class DiningSetup extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private boolean tablesOn;

  // Raises the version when only the tables or courses changed.
  @Column(nullable = false)
  private Instant changedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected DiningSetup() {}

  /**
   * The setup of a location that had none.
   *
   * @param locationId the location
   */
  public DiningSetup(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Turns tables on or off, or records that the tables or courses changed.
   *
   * @param tablesOn whether tills show tables
   * @param now the time
   */
  public void change(boolean tablesOn, Instant now) {
    this.tablesOn = tablesOn;
    this.changedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * Whether tills show tables.
   *
   * @return true when they do
   */
  public boolean isTablesOn() {
    return tablesOn;
  }

  /**
   * The version that {@code If-Match} checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }
}
