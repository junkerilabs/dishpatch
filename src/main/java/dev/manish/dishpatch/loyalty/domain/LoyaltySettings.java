package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.hibernate.annotations.OptimisticLock;

/**
 * The tenant's loyalty program: whether it is on, its signup bonus, its {@link ProgramTerms} and
 * the locations it runs at. One row per tenant, saved the first time an owner changes the defaults;
 * the program stays off until an owner enables it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_settings")
public class LoyaltySettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private boolean enabled;

  @Column(nullable = false)
  private int signupBonus;

  @Embedded private ProgramTerms terms;

  @OneToMany(mappedBy = "settings", cascade = CascadeType.ALL, orphanRemoval = true)
  // Locations live in their own table, so without this a change to them alone would not raise
  // the version.
  @OptimisticLock(excluded = false)
  private Set<LoyaltySettingsLocation> locations = new HashSet<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltySettings() {}

  private LoyaltySettings(ProgramTerms terms) {
    this.terms = terms;
  }

  /**
   * The settings a tenant starts with: the program off, no signup bonus and the default terms.
   *
   * @return new settings, not yet saved
   */
  public static LoyaltySettings defaults() {
    return new LoyaltySettings(ProgramTerms.DEFAULTS);
  }

  /**
   * Whether the program is on. While it is off, orders earn nothing and points cannot be spent.
   *
   * @return true when on
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * The points a member gets once, with their first order that earns points.
   *
   * @return the bonus, zero for none
   */
  public int getSignupBonus() {
    return signupBonus;
  }

  /**
   * The rules for earning, paying with points, tiers and expiry.
   *
   * @return the terms
   */
  public ProgramTerms terms() {
    return terms;
  }

  /**
   * The locations the program is limited to.
   *
   * @return the location ids; empty when it runs at every location
   */
  public Set<UUID> locationIds() {
    return locations.stream()
        .map(LoyaltySettingsLocation::getLocationId)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Whether the program runs at a location: it is on, and either limited to no locations or to this
   * one among others.
   *
   * @param locationId the location
   * @return true when orders there earn and spend points
   */
  public boolean runsAt(UUID locationId) {
    return enabled && (locations.isEmpty() || locationIds().contains(locationId));
  }

  /**
   * The optimistic-lock version, raised by every change, the locations included.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Replaces every setting. Locations that stay keep their rows, so a location is never removed and
   * added again in one flush, which the unique key would refuse.
   *
   * @param enabled whether the program is on
   * @param signupBonus the points paid once with a member's first earning order, zero or more
   * @param terms the program's terms
   * @param locationIds the locations it is limited to; empty for every location
   * @throws IllegalArgumentException if the signup bonus is negative
   */
  public void replace(boolean enabled, int signupBonus, ProgramTerms terms, Set<UUID> locationIds) {
    if (signupBonus < 0) {
      throw new IllegalArgumentException("A signup bonus cannot be negative");
    }
    this.enabled = enabled;
    this.signupBonus = signupBonus;
    this.terms = Objects.requireNonNull(terms, "terms");
    Set<UUID> wanted = Set.copyOf(locationIds);
    locations.removeIf(location -> !wanted.contains(location.getLocationId()));
    Set<UUID> kept = locationIds();
    wanted.stream()
        .filter(locationId -> !kept.contains(locationId))
        .forEach(locationId -> locations.add(new LoyaltySettingsLocation(this, locationId)));
  }
}
