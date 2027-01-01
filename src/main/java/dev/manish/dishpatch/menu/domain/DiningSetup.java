package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.menu.DiningRooms.ServiceChargeRule;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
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

  // All three are about the service charge (KAN-492); without a percent there is none.
  private BigDecimal serviceChargePercent;

  private Integer serviceChargeGuests;

  @Column(nullable = false)
  private boolean serviceChargeTaxed;

  // How staff serve a table, and when its time turns yellow and red.
  @Embedded private TableRules rules = TableRules.DEFAULT;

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
   * @param serviceCharge the service charge, or empty for none
   * @param rules how staff serve a table
   * @param now the time
   */
  public void change(
      boolean tablesOn, Optional<ServiceChargeRule> serviceCharge, TableRules rules, Instant now) {
    this.rules = Objects.requireNonNull(rules, "rules");
    this.tablesOn = tablesOn;
    this.serviceChargePercent = serviceCharge.map(ServiceChargeRule::percent).orElse(null);
    this.serviceChargeGuests = serviceCharge.flatMap(ServiceChargeRule::fromGuests).orElse(null);
    this.serviceChargeTaxed = serviceCharge.map(ServiceChargeRule::taxed).orElse(false);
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
   * The service charge.
   *
   * @return the owner's setting, or empty for none
   */
  public Optional<ServiceChargeRule> getServiceCharge() {
    return Optional.ofNullable(serviceChargePercent)
        .map(percent ->
            new ServiceChargeRule(
                percent, Optional.ofNullable(serviceChargeGuests), serviceChargeTaxed));
  }

  /**
   * How staff serve a table.
   *
   * @return what the owner wants asked, and after how many minutes a table is here long
   */
  public TableRules getRules() {
    return rules;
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
