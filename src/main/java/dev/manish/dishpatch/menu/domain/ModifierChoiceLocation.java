package dev.manish.dishpatch.menu.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A location's own availability for a choice of a shared modifier group (KAN-89). Without one, the
 * choice's own availability applies.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "menu_modifier_choice_locations")
public class ModifierChoiceLocation extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID choiceId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private boolean available;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ModifierChoiceLocation() {}

  /**
   * A location's availability for a choice.
   *
   * @param choiceId the choice
   * @param locationId the location
   * @param available whether customers at the location can pick it
   */
  public ModifierChoiceLocation(UUID choiceId, UUID locationId, boolean available) {
    this.choiceId = Objects.requireNonNull(choiceId, "choiceId");
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.available = available;
  }

  /**
   * Changes whether customers at the location can pick the choice.
   *
   * @param available the new availability
   */
  public void makeAvailable(boolean available) {
    this.available = available;
  }

  /**
   * The choice.
   *
   * @return the choice id
   */
  public UUID getChoiceId() {
    return choiceId;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Whether customers at the location can pick the choice.
   *
   * @return true when they can
   */
  public boolean isAvailable() {
    return available;
  }
}
