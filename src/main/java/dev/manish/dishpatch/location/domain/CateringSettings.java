package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One location's catering settings (KAN-302): what it accepts and the hours it hands catering
 * orders over in. A location without a row takes no catering orders.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "catering_settings")
public class CateringSettings extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Embedded private CateringRules rules = CateringRules.DEFAULT;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(nullable = false)
  private List<OpeningWindow> hours = List.of();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CateringSettings() {}

  /**
   * A location's first settings, with catering off.
   *
   * @param locationId the location
   */
  public CateringSettings(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Replaces the settings.
   *
   * @param rules what the location accepts
   * @param hours the weekly windows orders are handed over in, in local time
   * @throws IllegalArgumentException if catering is on with no hours
   */
  public void change(CateringRules rules, List<OpeningWindow> hours) {
    if (rules.enabled() && hours.isEmpty()) {
      throw new IllegalArgumentException("Catering needs hours");
    }
    this.rules = rules;
    this.hours = List.copyOf(hours);
  }

  /**
   * What the location accepts.
   *
   * @return the rules
   */
  public CateringRules getRules() {
    return rules;
  }

  /**
   * When it hands catering orders over.
   *
   * @return the weekly windows
   */
  public List<OpeningWindow> getHours() {
    return List.copyOf(hours);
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
